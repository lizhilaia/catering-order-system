package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.ReportSummaryVO;
import com.catering.mapper.ReportMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 统计报表（I-15，任务书 3.4 A-08、4.3、10.2）。只读，全部聚合在数据库完成。
 *
 * <h3>门店口径（与 {@link DishStoreGuard} 的有意差异）</h3>
 * <ul>
 *   <li>总部 + 未传 {@code storeId} → {@code ALL}（跨店汇总，{@code stores[]} 列全部门店）；</li>
 *   <li>总部 + 传 {@code storeId} → {@code STORE}（单店下钻）；门店不存在 → 404；</li>
 *   <li>店长 → 一律令牌门店；传他店在 {@link com.catering.security.StoreScopeInterceptor} 处已是 403，
 *       服务层 {@code assertOwned} 再兜一次（路径里没有 storeId 时拦截器管不到）。</li>
 * </ul>
 * 与 {@code DishStoreGuard.resolveReadStore}「总部必须显式传 storeId」不同，原因是 doc1 4.3 要求
 * 「总部看板提供跨店汇总与单店下钻」，报表的缺省语义就是汇总。
 *
 * <h3>时区与窗口</h3>
 * 默认「今日」取 {@link LocalDate#now()}（JVM 默认时区），窗口 {@code [from 00:00, to+1 00:00)} 右开，
 * 不混用 MySQL 的 {@code CURDATE()}（见 README 7.23.5）。
 *
 * <h3>退款归期</h3>
 * 退款按<b>订单归属期</b>（退款单 join 统计订单集）归集，只扣 {@code audit_status=1}；
 * I-14 交班的 {@code refund_amount} 按 {@code audit_at} 归集，两者<b>不可直接相减</b>（README 7.23.4）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportService {

    /** 时间窗上限（含首尾）：92 天；93 天即 4001。 */
    static final int MAX_RANGE_DAYS = 92;
    /** 菜品排行截断条数（页面标题标 TOP 10）。 */
    static final int TOP_DISH_LIMIT = 10;
    /** 时段桶数：0–23，服务端补零。 */
    static final int HOURS = 24;

    static final String SORT_SALES = "sales";
    static final String SORT_AMOUNT = "amount";

    static final String MODE_ALL = "ALL";
    static final String MODE_STORE = "STORE";
    static final String ALL_STORE_NAME = "全部门店";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private final ReportMapper reportMapper;

    public ReportSummaryVO summary(LoginUser user, Long storeId, LocalDate dateFrom, LocalDate dateTo, String sort) {
        LocalDate to = dateTo == null ? LocalDate.now() : dateTo;
        LocalDate from = dateFrom == null ? to : dateFrom;
        assertRange(from, to);
        boolean byAmount = parseSort(sort);

        ReportSummaryVO.Scope scope = resolveScope(user, storeId);
        Long filter = MODE_ALL.equals(scope.mode()) ? null : scope.storeId();

        LocalDateTime fromTime = from.atStartOfDay();
        LocalDateTime toTime = to.plusDays(1).atStartOfDay();

        Map<String, Object> summary = reportMapper.summary(filter, fromTime, toTime);
        BigDecimal gross = money(decimal(summary, "gross"));
        BigDecimal discount = money(decimal(summary, "discount"));
        long orderCount = number(summary, "cnt").longValue();

        Map<String, Object> refunds = reportMapper.refunds(filter, fromTime, toTime);
        BigDecimal refund = money(decimal(refunds, "refund_amt"));
        BigDecimal pendingRefund = money(decimal(refunds, "pending_amt"));
        long refundedOrders = number(refunds, "refunded_cnt").longValue();

        long cancelled = reportMapper.cancelled(filter, fromTime, toTime);

        ReportSummaryVO.Kpi kpi = new ReportSummaryVO.Kpi(gross, refund, pendingRefund,
                money(gross.subtract(refund)), discount, orderCount, refundedOrders, cancelled);

        return new ReportSummaryVO(scope,
                new ReportSummaryVO.Range(from.format(DATE), to.format(DATE),
                        (int) (ChronoUnit.DAYS.between(from, to) + 1)),
                kpi,
                hours(filter, fromTime, toTime),
                dishes(filter, fromTime, toTime, byAmount),
                MODE_ALL.equals(scope.mode()) ? storeRows(fromTime, toTime) : List.of());
    }

    // ------------------------------------------------------------------ 时段

    /** 24 桶补零：聚合只返回有数据的桶，这里按 0–23 重建，保证前端不用处理缺桶。 */
    private List<ReportSummaryVO.Hour> hours(Long storeId, LocalDateTime from, LocalDateTime to) {
        BigDecimal[] revenue = new BigDecimal[HOURS];
        long[] count = new long[HOURS];
        for (int i = 0; i < HOURS; i++) {
            revenue[i] = ZERO;
        }
        for (Map<String, Object> row : reportMapper.hours(storeId, from, to)) {
            int h = number(row, "h").intValue();
            if (h < 0 || h >= HOURS) {
                continue;
            }
            count[h] = number(row, "cnt").longValue();
            revenue[h] = money(decimal(row, "revenue"));
        }
        List<ReportSummaryVO.Hour> hours = new ArrayList<>(HOURS);
        for (int i = 0; i < HOURS; i++) {
            hours.add(new ReportSummaryVO.Hour(i, count[i], revenue[i]));
        }
        return hours;
    }

    private List<ReportSummaryVO.DishRow> dishes(Long storeId, LocalDateTime from, LocalDateTime to,
                                                 boolean byAmount) {
        List<ReportSummaryVO.DishRow> rows = new ArrayList<>();
        for (Map<String, Object> row : reportMapper.topDishes(storeId, from, to, byAmount, TOP_DISH_LIMIT)) {
            rows.add(new ReportSummaryVO.DishRow(number(row, "dish_id").longValue(),
                    text(row, "dish_name"), number(row, "qty").longValue(), money(decimal(row, "amount"))));
        }
        return rows;
    }

    private List<ReportSummaryVO.StoreRow> storeRows(LocalDateTime from, LocalDateTime to) {
        List<ReportSummaryVO.StoreRow> rows = new ArrayList<>();
        for (Map<String, Object> row : reportMapper.storeRows(from, to)) {
            BigDecimal gross = money(decimal(row, "gross"));
            BigDecimal refund = money(decimal(row, "refund_amt"));
            rows.add(new ReportSummaryVO.StoreRow(number(row, "store_id").longValue(), text(row, "store_name"),
                    gross, refund, money(gross.subtract(refund)), number(row, "cnt").longValue()));
        }
        return rows;
    }

    // ------------------------------------------------------------------ 门店与参数

    private ReportSummaryVO.Scope resolveScope(LoginUser user, Long storeId) {
        if (user.isHq()) {
            if (storeId == null) {
                return new ReportSummaryVO.Scope(MODE_ALL, null, ALL_STORE_NAME);
            }
            return new ReportSummaryVO.Scope(MODE_STORE, storeId, requireStoreName(storeId));
        }
        if (storeId != null && !storeId.equals(user.getStoreId())) {
            // 拦截器已拦 403，这里兜一次：路径/参数口径变化时也不会泄露他店数据
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问其他门店的数据");
        }
        return new ReportSummaryVO.Scope(MODE_STORE, user.getStoreId(), requireStoreName(user.getStoreId()));
    }

    private String requireStoreName(Long storeId) {
        Map<String, Object> store = reportMapper.store(storeId);
        if (store == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "门店不存在");
        }
        return text(store, "store_name");
    }

    private void assertRange(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days > MAX_RANGE_DAYS) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "统计跨度不能超过 " + MAX_RANGE_DAYS + " 天");
        }
    }

    /** 白名单：{@code sales}（默认）与 {@code amount}；其它一律 4001，不把用户串拼进 SQL。 */
    private boolean parseSort(String sort) {
        if (sort == null || sort.isBlank() || SORT_SALES.equalsIgnoreCase(sort.trim())) {
            return false;
        }
        if (SORT_AMOUNT.equalsIgnoreCase(sort.trim())) {
            return true;
        }
        throw new BizException(ErrorCode.PARAM_ERROR, "排序口径只能是 " + SORT_SALES + " 或 " + SORT_AMOUNT);
    }

    // ------------------------------------------------------------------ 取值与精度

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal decimal(Map<String, Object> row, String key) {
        Object value = value(row, key);
        if (value == null) {
            return ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(value.toString());
    }

    private static Number number(Map<String, Object> row, String key) {
        Object value = value(row, key);
        if (value == null) {
            return 0L;
        }
        return value instanceof Number num ? num : new BigDecimal(value.toString());
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = value(row, key);
        return value == null ? "" : value.toString();
    }

    /** MySQL 别名大小写随驱动/方言变化，这里忽略大小写取值，避免部署环境差异。 */
    private static Object value(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        Object direct = row.get(key);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}