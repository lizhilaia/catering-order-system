package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.OrderItemStatus;
import com.catering.common.OrderStatus;
import com.catering.dto.KitchenTicketLogVO;
import com.catering.dto.KitchenTicketVO;
import com.catering.entity.BizOrder;
import com.catering.entity.OperationLog;
import com.catering.entity.OrderItem;
import com.catering.entity.Store;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.OperationLogMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 后厨制作单：组装打印内容与记录打印尝试（浏览器打印，不接云端/热敏硬件）。
 * <p>
 * 与 POS 小票（{@link PosReceiptService}）是两条独立链路：
 * <ul>
 *   <li>权限不同：制作单属 {@code kds:view}（后厨），小票属 {@code order:settle}（收银）；</li>
 *   <li>可打印状态不同：制作单只允许待接单(0)/制作中(1)，小票只允许已结账(3)；</li>
 *   <li>日志 action 不同：「打印制作单 / 重打制作单」，与「打印小票 / 重打小票」互不干扰计数。</li>
 * </ul>
 * 浏览器无法检测硬件失败与用户取消，日志只记可观测三态（PRINTED / BLOCKED / ERROR），不是出纸凭证。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KdsTicketService {

    public static final String ACTION_PRINT = "打印制作单";
    public static final String ACTION_REPRINT = "重打制作单";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final StoreMapper storeMapper;
    private final OperationLogMapper operationLogMapper;
    private final OperationLogService operationLog;

    /** 制作单内容：服务端组装，只读；预览不计入打印次数。 */
    public KitchenTicketVO ticket(LoginUser user, Long orderId) {
        Long storeId = requireStore(user);
        BizOrder order = requirePrintableOrder(storeId, orderId);
        Store store = storeMapper.selectById(storeId);
        List<OrderItem> items = activeItems(orderId);
        return new KitchenTicketVO(
                store == null || store.getStoreName() == null || store.getStoreName().isBlank()
                        ? "未知门店" : store.getStoreName(),
                order.getTableNo() == null ? "" : order.getTableNo(),
                order.getOrderNo(),
                format(order.getCreatedAt()),
                format(LocalDateTime.now()),
                items.stream()
                        .map(item -> new KitchenTicketVO.Item(item.getId(), item.getDishName(),
                                item.getSkuName() == null ? "" : item.getSkuName(),
                                item.getQuantity(), item.getRemark() == null ? "" : item.getRemark()))
                        .toList(),
                order.getRemark() == null ? "" : order.getRemark(),
                printCount(storeId, orderId)
        );
    }

    /** 记录一次打印尝试：第 1 次「打印制作单」，之后「重打制作单」；返回含本次的累计次数与服务端时间。 */
    public KitchenTicketLogVO log(LoginUser user, Long orderId, String resultRaw) {
        Long storeId = requireStore(user);
        String result = normalizeResult(resultRaw);
        BizOrder order = requirePrintableOrder(storeId, orderId);
        int seq = printCount(storeId, orderId) + 1;
        String action = seq == 1 ? ACTION_PRINT : ACTION_REPRINT;
        int lines = activeItems(orderId).size();
        String detail = "订单 " + order.getOrderNo()
                + " 第" + seq + "次打印制作单 结果=" + result
                + " 明细" + lines + "行"
                + " 桌号=" + (order.getTableNo() == null ? "" : order.getTableNo());
        operationLog.record(user, action, OperationLogService.OBJECT_ORDER, orderId, detail);
        log.info("KDS 制作单打印记录 storeId={} orderNo={} seq={} result={}", storeId, order.getOrderNo(), seq, result);
        return new KitchenTicketLogVO(seq, action, format(LocalDateTime.now()));
    }

    // ---------------------------------------------------------------- 内部

    private BizOrder requirePrintableOrder(Long storeId, Long orderId) {
        BizOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (!storeId.equals(order.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的订单");
        }
        if (!Integer.valueOf(OrderStatus.PENDING.getCode()).equals(order.getStatus())
                && !Integer.valueOf(OrderStatus.COOKING.getCode()).equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + OrderStatus.labelOf(order.getStatus()) + "」，不允许打印制作单");
        }
        return order;
    }

    private List<OrderItem> activeItems(Long orderId) {
        return itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .ne(OrderItem::getStatus, OrderItemStatus.REFUNDED.getCode())
                .orderByAsc(OrderItem::getId));
    }

    private int printCount(Long storeId, Long orderId) {
        Long count = operationLogMapper.selectCount(new LambdaQueryWrapper<OperationLog>()
                .eq(OperationLog::getStoreId, storeId)
                .eq(OperationLog::getObjectType, OperationLogService.OBJECT_ORDER)
                .eq(OperationLog::getObjectId, orderId)
                .in(OperationLog::getAction, ACTION_PRINT, ACTION_REPRINT));
        return count == null ? 0 : count.intValue();
    }

    /** 复用 POS 小票同一套可观测三态白名单（同包静态常量）。 */
    private static String normalizeResult(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase();
        if (!PosReceiptService.RESULTS.contains(value)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "打印结果只能是 PRINTED / BLOCKED / ERROR");
        }
        return value;
    }

    private static String format(LocalDateTime value) {
        return value == null ? "" : TIME.format(value);
    }

    /** 门店只从令牌取；总部（storeId=0）拒绝进入后厨，与 KDS 列表同口径。 */
    private static Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId <= 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持后厨看板，请用门店账号登录");
        }
        return storeId;
    }
}
