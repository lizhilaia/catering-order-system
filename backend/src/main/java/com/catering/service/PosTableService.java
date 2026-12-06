package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.common.OrderStatus;
import com.catering.dto.PosTableVO;
import com.catering.entity.BizOrder;
import com.catering.entity.DiningTable;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.DiningTableMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * POS 桌台总览与开台 / 清台（I-11，任务书 P-01/P-02、4.2 表12、7.3）。
 *
 * <h3>状态只由业务流程写</h3>
 * 本服务只提供两个动作：开台 0→1、清台 4→0；不存在「把桌台设成任意状态」的方法。
 * 3 待结账 / 4 待清台由 I-12 结账写入，本服务只读。
 *
 * <h3>并发：先拿桌台行锁，再判定，再普通 UPDATE</h3>
 * 开台与清台都先 {@code SELECT ... FOR UPDATE} 锁住同一张桌台，把同一桌的并发动作串行化，
 * 然后才判定状态 / 未结账订单，最后执行不带子查询的普通 UPDATE。影响 0 行即拒绝。
 * <p>
 * <b>不能把 EXISTS 子查询塞进 UPDATE</b>：M-02 已实测，InnoDB 对 DML 子查询做隐式锁定读，
 * 并发下会把第二条合法请求卡到 {@code innodb_lock_wait_timeout} 或死锁，最终变成 5000。
 * <p>
 * <b>持锁后查订单为什么安全</b>：I-06 的下单事务必须先 UPDATE 同一张桌台
 * （{@code OrderService.markTableOrdered}）才能提交；那条 UPDATE 会被本事务的行锁挡住，
 * 因此锁内不会出现新的、对本事务可见的未结账订单。锁外到达的下单会在清台提交后把桌台置 2，
 * 不会留下「已清台但仍挂着未结账单」的状态。
 *
 * <h3>金额</h3>
 * 卡片金额 = 该桌未结账订单（status ∈ 0/1/2 且 deleted=0）的 {@code pay_amount} 合计；
 * 列表阶段用「一次查桌台 + 一次查订单」两条 SQL 完成，不做 N+1。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosTableService {

    static final String ACTION_OPEN = "开台";
    static final String ACTION_CLEAR = "清台";

    private final DiningTableMapper tableMapper;
    private final BizOrderMapper orderMapper;
    private final OperationLogService operationLogService;
    private final PushService pushService;

    /** 本店全部桌台 + 每桌当前未结账金额；不分页，区域/关键词筛选由前端完成。 */
    public List<PosTableVO> list(LoginUser user) {
        Long storeId = requireStore(user);
        List<DiningTable> tables = tableMapper.selectList(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getStoreId, storeId)
                .orderByAsc(DiningTable::getArea)
                .orderByAsc(DiningTable::getTableNo));
        Map<Long, BigDecimal> amounts = unsettledAmounts(storeId);
        return tables.stream()
                .map(table -> toVO(table, amounts.getOrDefault(table.getId(), BigDecimal.ZERO)))
                .toList();
    }

    /** 开台：只允许 0→1。锁行 → 判当前状态 → 普通条件 UPDATE。 */
    @Transactional
    public PosTableVO open(LoginUser user, Long tableId) {
        Long storeId = requireStore(user);
        DiningTable table = lockTable(storeId, tableId);
        if (table == null) {
            throw tableMissing(tableId, storeId);
        }
        if (!isStatus(table, DiningTableStatus.IDLE)) {
            throw unavailable(table, ACTION_OPEN);
        }
        int rows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .eq(DiningTable::getStatus, DiningTableStatus.IDLE.getCode())
                .set(DiningTable::getStatus, DiningTableStatus.OPENED.getCode()));
        if (rows == 0) {
            throw stateChanged(tableId, storeId, ACTION_OPEN);
        }
        table.setStatus(DiningTableStatus.OPENED.getCode());
        operationLogService.record(user, ACTION_OPEN, OperationLogService.OBJECT_TABLE, tableId,
                detail(table, DiningTableStatus.IDLE, DiningTableStatus.OPENED, user));
        pushService.pushTableStatusAfterCommit(storeId, tableId, DiningTableStatus.OPENED.getCode());
        return toVO(table, amountOf(storeId, tableId));
    }

    /** 清台：只允许 4→0，且该桌没有未结账订单（status ∈ 0/1/2 且 deleted=0）。 */
    @Transactional
    public PosTableVO clear(LoginUser user, Long tableId) {
        Long storeId = requireStore(user);
        DiningTable table = lockTable(storeId, tableId);
        if (table == null) {
            throw tableMissing(tableId, storeId);
        }
        if (!isStatus(table, DiningTableStatus.PENDING_CLEAN)) {
            throw unavailable(table, ACTION_CLEAR);
        }

        long unsettled = orderMapper.selectCount(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode()));
        if (unsettled > 0) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE,
                    "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，仍有 "
                            + unsettled + " 张未结账订单，不允许清台");
        }

        int rows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .eq(DiningTable::getStatus, DiningTableStatus.PENDING_CLEAN.getCode())
                .set(DiningTable::getStatus, DiningTableStatus.IDLE.getCode()));
        if (rows == 0) {
            throw stateChanged(tableId, storeId, ACTION_CLEAR);
        }
        table.setStatus(DiningTableStatus.IDLE.getCode());
        operationLogService.record(user, ACTION_CLEAR, OperationLogService.OBJECT_TABLE, tableId,
                detail(table, DiningTableStatus.PENDING_CLEAN, DiningTableStatus.IDLE, user));
        pushService.pushTableStatusAfterCommit(storeId, tableId, DiningTableStatus.IDLE.getCode());
        return toVO(table, amountOf(storeId, tableId));
    }

    // ------------------------------------------------------------------ 查询

    /** 当前读 + 行锁：同一张桌台的开台/清台串行化，也是「持锁后查订单安全」的前提。 */
    private DiningTable lockTable(Long storeId, Long tableId) {
        return tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .last("FOR UPDATE"));
    }

    /** 列表金额：一次查完所有桌台的未结账订单，再在内存里按桌台求和（无 N+1）。 */
    private Map<Long, BigDecimal> unsettledAmounts(Long storeId) {
        List<BizOrder> rows = orderMapper.selectList(new LambdaQueryWrapper<BizOrder>()
                .select(BizOrder::getTableId, BizOrder::getPayAmount)
                .eq(BizOrder::getStoreId, storeId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode()));
        Map<Long, BigDecimal> amounts = new HashMap<>();
        for (BizOrder row : rows) {
            amounts.merge(row.getTableId(), money(row.getPayAmount()), BigDecimal::add);
        }
        return amounts;
    }

    /** 单桌金额（开台/清台返回卡片用）：同样只算 0/1/2。 */
    private BigDecimal amountOf(Long storeId, Long tableId) {
        List<BizOrder> rows = orderMapper.selectList(new LambdaQueryWrapper<BizOrder>()
                .select(BizOrder::getPayAmount)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode()));
        BigDecimal sum = BigDecimal.ZERO;
        for (BizOrder row : rows) {
            sum = sum.add(money(row.getPayAmount()));
        }
        return sum.setScale(2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 判定与异常

    /**
     * 锁行查不到时的区分：不存在 404、他店 403；逻辑删除也在 selectById 里按不存在处理。
     * 这次查询只用于错误语义，不参与状态判定。
     */
    private BizException tableMissing(Long tableId, Long storeId) {
        DiningTable existing = tableMapper.selectById(tableId);
        if (existing == null) {
            return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(existing.getStoreId())) {
            return new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
    }

    /** 影响 0 行（锁内理论上不会发生）时的兜底：重新区分不存在 / 他店 / 状态已变。 */
    private BizException stateChanged(Long tableId, Long storeId, String action) {
        DiningTable current = tableMapper.selectById(tableId);
        if (current == null) {
            return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(current.getStoreId())) {
            return new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        return unavailable(current, action);
    }

    private BizException unavailable(DiningTable table, String action) {
        return new BizException(ErrorCode.TABLE_UNAVAILABLE,
                "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，不允许" + action);
    }

    private boolean isStatus(DiningTable table, DiningTableStatus expected) {
        return Integer.valueOf(expected.getCode()).equals(table.getStatus());
    }

    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId == 0L) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持收银台，请用门店账号登录");
        }
        return storeId;
    }

    // ------------------------------------------------------------------ 视图

    /** 服务人员口径：令牌账号同时是操作人与服务人员；优先展示姓名，缺省用账号名。 */
    private String detail(DiningTable table, DiningTableStatus from, DiningTableStatus to, LoginUser user) {
        return "桌台 " + table.getTableNo() + " " + from.getCode() + "→" + to.getCode()
                + "，服务人员=" + serviceName(user);
    }

    private String serviceName(LoginUser user) {
        String realName = user.getRealName();
        return realName == null || realName.isBlank() ? user.getUsername() : realName;
    }

    private PosTableVO toVO(DiningTable table, BigDecimal amount) {
        DiningTableStatus status = statusOf(table.getStatus());
        return new PosTableVO(table.getId(), table.getTableNo(), table.getArea(),
                status.getCode(), status.getLabel(), status.getColor(),
                money(amount));
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private DiningTableStatus statusOf(Integer code) {
        for (DiningTableStatus value : DiningTableStatus.values()) {
            if (value.getCode() == (code == null ? -1 : code)) {
                return value;
            }
        }
        throw new BizException(ErrorCode.ERROR, "桌台状态值非法：" + code);
    }
}