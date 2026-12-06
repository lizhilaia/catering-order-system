package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.OrderSource;
import com.catering.common.OrderStatus;
import com.catering.common.PageResult;
import com.catering.dto.AdminOrderDetailVO;
import com.catering.dto.AdminOrderRowVO;
import com.catering.dto.OrderItemVO;
import com.catering.entity.BizOrder;
import com.catering.mapper.BizOrderMapper;
import com.catering.security.LoginUser;
import com.catering.security.StoreScopeInterceptor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 后台订单查询与导出（I-07）。只读，不碰状态：接单/出餐属 I-09，结算与优惠属 I-12。
 *
 * <h3>门店口径沿用菜品列表</h3>
 * 总部必须显式传 storeId（缺失 4001），店长一律取令牌门店；门店解析直接复用
 * {@link DishStoreGuard#resolveReadStore}，与菜品列表共用同一处实现，不各自写一遍；
 * 店长传他店在 {@link StoreScopeInterceptor} 就被 403 拦掉，进不到本类。详情按 id 查出来后
 * 再调 {@link StoreScopeInterceptor#assertStoreAccess} 比一次归属——路径里没有 storeId，
 * 拦截器管不到，只能在服务层补。
 *
 * <h3>日期是「按下单时间」而不是按业务日</h3>
 * {@code created_at >= dateFrom 00:00} 且 {@code created_at < (dateTo+1) 00:00}。
 * 用 {@code <= dateTo 23:59:59} 会漏掉 23:59:59.5 这种带小数秒的记录，所以取右开区间。
 *
 * <h3>CSV 为什么手写</h3>
 * 任务书明确禁止引入 POI / EasyExcel；.xlsx 是 zip 容器，没有依赖做不出来，而验收要的是
 * 「Excel 打开中文不乱码 + 列与页面一致」，UTF-8 BOM 的 CSV 正好够用，也不用碰 pom.xml。
 * 每个字段都加引号、内部引号翻倍，逗号/换行/引号一次解决，不做「含逗号才加引号」的条件分支——
 * 那种写法漏一个分号或换行就串行。
 *
 * <h3>导出上限</h3>
 * 先 count 再取前 1 万行。只 LIMIT 1 万无法知道还有多少没导出来，
 * 超出必须 warn 一条（运维要能回答「为什么文件正好 1 万行」），但仍返回文件而不是报错。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminOrderQueryService {

    /** 单次导出行数上限，超出截断并 warn。 */
    static final int EXPORT_MAX_ROWS = 10_000;

    /** 分页每页上限。 */
    static final int MAX_PAGE_SIZE = 100;

    /** 与页面数据列逐列一致的表头，顺序不可调（验收项 3）。 */
    static final String[] CSV_HEADER = {"订单号", "桌台", "来源", "金额", "状态", "下单时间"};

    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final String ORDER_NOT_FOUND = "订单不存在";

    private final BizOrderMapper orderMapper;
    private final CustomerOrderQueryService customerOrderQueryService;
    private final DishStoreGuard storeGuard;

    // ---------------------------------------------------------------- 列表

    /**
     * 订单分页。排序 {@code created_at desc, id desc}——同秒下单时 id 兜底保证翻页稳定，
     * 否则同一秒内的记录顺序不定，第二页可能重复或漏掉一条。
     */
    public PageResult<AdminOrderRowVO> page(LoginUser user, Long storeId,
                                             LocalDate dateFrom, LocalDate dateTo,
                                             Integer status, long pageNum, long pageSize) {
        Long target = storeGuard.resolveReadStore(user, storeId);
        assertFilters(dateFrom, dateTo, status);
        assertPage(pageNum, pageSize);

        Page<BizOrder> result = orderMapper.selectPage(new Page<>(pageNum, pageSize),
                filter(target, dateFrom, dateTo, status));
        List<AdminOrderRowVO> rows = result.getRecords().stream()
                .map(AdminOrderQueryService::toRow)
                .toList();
        return PageResult.of(rows, result.getTotal(), result.getCurrent(), result.getSize());
    }

    // ---------------------------------------------------------------- 详情

    /**
     * 按订单主键取详情。不存在 404；店长查他店订单 403（不是 404，员工有权限就该知道自己越界了）。
     * 归属校验走 {@link StoreScopeInterceptor#assertStoreAccess}，当前账号由 {@code UserContext} 提供，
     * 所以签名里不再重复传 LoginUser——传了也不用，容易误导成“可以代他人查”。
     */
    public AdminOrderDetailVO detail(Long orderId) {
        BizOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, ORDER_NOT_FOUND);
        }
        StoreScopeInterceptor.assertStoreAccess(order.getStoreId());
        List<OrderItemVO> items = customerOrderQueryService.listItems(order.getId());
        return new AdminOrderDetailVO(
                order.getId(),
                order.getOrderNo(),
                order.getStoreId(),
                order.getTableNo(),
                order.getGuestCount(),
                order.getSource(),
                OrderSource.labelOf(order.getSource()),
                order.getStatus(),
                OrderStatus.labelOf(order.getStatus()),
                order.getTotalAmount(),
                order.getDiscountAmount(),
                order.getPayAmount(),
                order.getRemark() == null ? "" : order.getRemark(),
                order.getCreatedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getSettledAt(),
                items);
    }

    // ---------------------------------------------------------------- 导出

    /**
     * 导出 CSV 文本（含 UTF-8 BOM），筛选条件与列表完全一致，不分页。
     * 金额取 payAmount，与页面「金额」列同源，保证两处永不打架。
     */
    public String exportCsv(LoginUser user, Long storeId, LocalDate dateFrom, LocalDate dateTo, Integer status) {
        Long target = storeGuard.resolveReadStore(user, storeId);
        assertFilters(dateFrom, dateTo, status);

        long matched = orderMapper.selectCount(filter(target, dateFrom, dateTo, status));
        List<BizOrder> orders = orderMapper.selectList(
                filter(target, dateFrom, dateTo, status).last("LIMIT " + EXPORT_MAX_ROWS));
        if (matched > EXPORT_MAX_ROWS) {
            log.warn("订单导出命中 {} 行，超过上限 {}，仅导出前 {} 行 storeId={} dateFrom={} dateTo={} status={}",
                    matched, EXPORT_MAX_ROWS, EXPORT_MAX_ROWS, target, dateFrom, dateTo, status);
        }

        StringBuilder csv = new StringBuilder(orders.size() * 64 + 128);
        // UTF-8 BOM：没有它 Excel 会按本地编码（GBK）解，中文全乱
        csv.append('\uFEFF');
        appendRow(csv, CSV_HEADER);
        for (BizOrder order : orders) {
            AdminOrderRowVO row = toRow(order);
            appendRow(csv, row.orderNo(), row.tableNo(), row.sourceLabel(),
                    money(row.payAmount()), row.statusLabel(), time(row.createdAt()));
        }
        return csv.toString();
    }

    /** 导出文件名，纯 ASCII，避免响应头编码问题。 */
    public static String exportFileName(LocalDate dateFrom, LocalDate dateTo) {
        if (dateFrom == null && dateTo == null) {
            return "orders-all.csv";
        }
        if (dateFrom != null && dateFrom.equals(dateTo)) {
            return "orders-" + dateFrom.format(FILE_DATE) + ".csv";
        }
        String from = dateFrom == null ? "start" : dateFrom.format(FILE_DATE);
        String to = dateTo == null ? "end" : dateTo.format(FILE_DATE);
        return "orders-" + from + "-" + to + ".csv";
    }

    // ---------------------------------------------------------------- 内部

    private void assertFilters(LocalDate dateFrom, LocalDate dateTo, Integer status) {
        if (status != null && !OrderStatus.isValid(status)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "订单状态非法，允许 0–5");
        }
        if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }
    }

    /**
     * 分页边界手工校验。不用 {@code @Min/@Max}：项目里没人处理 ConstraintViolationException，
     * 它会落到全局异常处理的 Exception 兜底上变成 500/5000，而不是要求的 4001。
     */
    private void assertPage(long pageNum, long pageSize) {
        if (pageNum < 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "页码至少为 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每页条数允许 1–100");
        }
    }

    private LambdaQueryWrapper<BizOrder> filter(Long storeId, LocalDate dateFrom, LocalDate dateTo, Integer status) {
        LambdaQueryWrapper<BizOrder> wrapper = new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId);
        if (dateFrom != null) {
            wrapper.ge(BizOrder::getCreatedAt, dateFrom.atStartOfDay());
        }
        if (dateTo != null) {
            wrapper.lt(BizOrder::getCreatedAt, dateTo.plusDays(1).atStartOfDay());
        }
        if (status != null) {
            wrapper.eq(BizOrder::getStatus, status);
        }
        return wrapper.orderByDesc(BizOrder::getCreatedAt).orderByDesc(BizOrder::getId);
    }

    private static AdminOrderRowVO toRow(BizOrder order) {
        return new AdminOrderRowVO(
                order.getId(),
                order.getOrderNo(),
                order.getTableNo(),
                order.getSource(),
                OrderSource.labelOf(order.getSource()),
                order.getStatus(),
                OrderStatus.labelOf(order.getStatus()),
                order.getTotalAmount(),
                order.getPayAmount(),
                order.getCreatedAt());
    }

    private static void appendRow(StringBuilder csv, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                csv.append(',');
            }
            csv.append('"').append(cells[i] == null ? "" : cells[i].replace("\"", "\"\"")).append('"');
        }
        csv.append("\r\n");
    }

    private static String money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String time(LocalDateTime value) {
        return value == null ? "" : CSV_TIME.format(value);
    }
}
