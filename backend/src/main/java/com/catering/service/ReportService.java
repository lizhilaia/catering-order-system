package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.ReportForecastVO;
import com.catering.dto.ReportSummaryVO;
import com.catering.mapper.ReportMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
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

    /** 销量预测历史窗口天数（近 14 个自然日，含今日，I-23）。 */
    static final int FORECAST_HISTORY_DAYS = 14;
    /** 销量预测默认外推天数与允许范围（1–14，I-23）。 */
    static final int FORECAST_DEFAULT_DAYS = 7;
    static final int FORECAST_MIN_HORIZON_DAYS = 1;
    static final int FORECAST_MAX_DAYS = 14;
    /** 有效历史天数（orderCount>0）下限：不足 3 天为空态（I-23）。 */
    static final int FORECAST_MIN_VALID_DAYS = 3;
    /** 回测留出天数：最近 3 天（x=11..13），用前 11 天拟合（I-23）。 */
    static final int FORECAST_BACKTEST_DAYS = 3;
    static final String FORECAST_MODEL_NAME = "最小二乘线性回归";
    static final String FORECAST_MODEL_DESC = "最小二乘线性回归（零依赖确定性算法）：以窗口首日（今日-13）为 x=0、今日为 x=13、明天为 x=14，"
            + "按指标对日序号拟合直线 ŷ = a + b·x；回测用前 11 天（x=0..10）拟合预测 x=11..13 对比真实值，"
            + "最终预测用全部 14 天拟合外推 x=14 起；订单量四舍五入、净营业额保留 2 位，负值截断为 0。"
            + "回测留出最近 3 天：MAE 在 3 天全量计算（缺数据日按 0），MAPE 只计真实值>0 的日期（百分数数值，2 位小数）。";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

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

    // ------------------------------------------------------------------ 销量预测（I-23）

    /**
     * 销量预测：历史窗口固定近 14 个自然日，按日聚合 S 的订单量与净营业额 → 未来 {@code days} 天预测。
     *
     * <p>不改 {@link #summary}：门店口径复用 {@link #resolveScope}，日聚合走 {@link ReportMapper#dailyOrders}
     * 与 {@link ReportMapper#dailyRefunds}（退款按订单归属期，与 7.23.2 一致）。算法、回测与边界口径见
     * {@link ReportForecastVO} 类注释与 README 7.26。
     */
    public ReportForecastVO forecast(LoginUser user, Long storeId, Integer days) {
        int horizon = days == null ? FORECAST_DEFAULT_DAYS : days;
        if (horizon < FORECAST_MIN_HORIZON_DAYS || horizon > FORECAST_MAX_DAYS) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "预测天数必须在 " + FORECAST_MIN_HORIZON_DAYS + "–" + FORECAST_MAX_DAYS + " 天之间");
        }
        ReportSummaryVO.Scope scope = resolveScope(user, storeId);
        Long filter = MODE_ALL.equals(scope.mode()) ? null : scope.storeId();

        LocalDate today = LocalDate.now();
        LocalDate first = today.minusDays(FORECAST_HISTORY_DAYS - 1);
        LocalDateTime fromTime = first.atStartOfDay();
        LocalDateTime toTime = today.plusDays(1).atStartOfDay();

        long[] counts = new long[FORECAST_HISTORY_DAYS];
        BigDecimal[] nets = new BigDecimal[FORECAST_HISTORY_DAYS];
        Arrays.fill(nets, ZERO);
        for (Map<String, Object> row : reportMapper.dailyOrders(filter, fromTime, toTime)) {
            int index = dayIndex(first, text(row, "d"));
            if (index < 0 || index >= FORECAST_HISTORY_DAYS) {
                continue;
            }
            counts[index] = number(row, "cnt").longValue();
            nets[index] = money(decimal(row, "gross"));
        }
        for (Map<String, Object> row : reportMapper.dailyRefunds(filter, fromTime, toTime)) {
            int index = dayIndex(first, text(row, "d"));
            if (index < 0 || index >= FORECAST_HISTORY_DAYS) {
                continue;
            }
            nets[index] = money(nets[index].subtract(decimal(row, "refund_amt")));
        }

        List<ReportForecastVO.Day> history = new ArrayList<>(FORECAST_HISTORY_DAYS);
        int validDays = 0;
        for (int i = 0; i < FORECAST_HISTORY_DAYS; i++) {
            history.add(new ReportForecastVO.Day(first.plusDays(i).format(DATE), counts[i], nets[i]));
            if (counts[i] > 0) {
                validDays++;
            }
        }

        if (validDays < FORECAST_MIN_VALID_DAYS) {
            // 有效历史天数不足 3 天（含全 0 窗口）：空态而非错误，仍返回 200；params 结构保留、各 Fit 为 null
            ReportForecastVO.Params emptyParams = new ReportForecastVO.Params(FORECAST_HISTORY_DAYS, 0,
                    FORECAST_HISTORY_DAYS - FORECAST_BACKTEST_DAYS, FORECAST_BACKTEST_DAYS,
                    FORECAST_MIN_VALID_DAYS, null, null, null, null);
            return new ReportForecastVO(scope, FORECAST_HISTORY_DAYS, horizon, history,
                    zeroForecast(today, horizon), forecastModel(emptyParams), null, true);
        }

        BigDecimal[] countSeries = new BigDecimal[FORECAST_HISTORY_DAYS];
        for (int i = 0; i < FORECAST_HISTORY_DAYS; i++) {
            countSeries[i] = BigDecimal.valueOf(counts[i]);
        }
        int fitDays = FORECAST_HISTORY_DAYS - FORECAST_BACKTEST_DAYS;
        ReportForecastVO.Fit countAll = linearFit(countSeries, FORECAST_HISTORY_DAYS);
        ReportForecastVO.Fit netAll = linearFit(nets, FORECAST_HISTORY_DAYS);
        ReportForecastVO.Fit countBacktest = linearFit(countSeries, fitDays);
        ReportForecastVO.Fit netBacktest = linearFit(nets, fitDays);
        ReportForecastVO.Accuracy accuracy = backtest(countBacktest, netBacktest, counts, nets);

        List<ReportForecastVO.Day> forecast = new ArrayList<>(horizon);
        for (int i = 0; i < horizon; i++) {
            int x = FORECAST_HISTORY_DAYS + i;   // 明天 = 14；今日 = 13；窗口首日 = 0
            forecast.add(new ReportForecastVO.Day(first.plusDays(x).format(DATE),
                    predictCount(countAll, x), predictNet(netAll, x)));
        }

        ReportForecastVO.Params params = new ReportForecastVO.Params(FORECAST_HISTORY_DAYS, 0,
                fitDays, FORECAST_BACKTEST_DAYS, FORECAST_MIN_VALID_DAYS,
                roundFit(countAll), roundFit(countBacktest), roundFit(netAll), roundFit(netBacktest));
        return new ReportForecastVO(scope, FORECAST_HISTORY_DAYS, horizon, history, forecast,
                forecastModel(params), accuracy, false);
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

    // ------------------------------------------------------------------ 销量预测辅助（I-23）

    private static ReportForecastVO.Model forecastModel(ReportForecastVO.Params params) {
        return new ReportForecastVO.Model(FORECAST_MODEL_NAME, FORECAST_MODEL_DESC, params);
    }

    /** 空/不足态预测：日期从明天起连续，指标全 0、金额 0.00。 */
    private static List<ReportForecastVO.Day> zeroForecast(LocalDate today, int horizon) {
        List<ReportForecastVO.Day> list = new ArrayList<>(horizon);
        for (int i = 1; i <= horizon; i++) {
            list.add(new ReportForecastVO.Day(today.plusDays(i).format(DATE), 0L, ZERO));
        }
        return list;
    }

    /** x 轴以窗口首日为 0；无法解析或越界返回 -1。 */
    private static int dayIndex(LocalDate first, String raw) {
        if (raw == null || raw.length() < 10) {
            return -1;
        }
        try {
            return (int) ChronoUnit.DAYS.between(first, LocalDate.parse(raw.substring(0, 10)));
        } catch (DateTimeParseException e) {
            return -1;
        }
    }

    /** 最小二乘线性拟合（x = 0..n-1）：b = (nΣxy − ΣxΣy) / (nΣx² − (Σx)²)，a = (Σy − bΣx) / n。 */
    private static ReportForecastVO.Fit linearFit(BigDecimal[] series, int n) {
        BigDecimal bn = BigDecimal.valueOf(n);
        BigDecimal sx = BigDecimal.ZERO;
        BigDecimal sy = BigDecimal.ZERO;
        BigDecimal sxy = BigDecimal.ZERO;
        BigDecimal sxx = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            BigDecimal x = BigDecimal.valueOf(i);
            BigDecimal y = series[i];
            sx = sx.add(x);
            sy = sy.add(y);
            sxy = sxy.add(x.multiply(y));
            sxx = sxx.add(x.multiply(x));
        }
        BigDecimal denominator = bn.multiply(sxx).subtract(sx.multiply(sx));
        BigDecimal slope = bn.multiply(sxy).subtract(sx.multiply(sy)).divide(denominator, MC);
        BigDecimal intercept = sy.subtract(slope.multiply(sx)).divide(bn, MC);
        return new ReportForecastVO.Fit(slope, intercept);
    }

    /** 回测：留出最近 3 天（x=11..13），用前 11 天拟合后的预测值与真实值比较。 */
    private static ReportForecastVO.Accuracy backtest(ReportForecastVO.Fit countFit, ReportForecastVO.Fit netFit,
                                                      long[] counts, BigDecimal[] nets) {
        int start = FORECAST_HISTORY_DAYS - FORECAST_BACKTEST_DAYS;
        BigDecimal countAbsSum = BigDecimal.ZERO;
        BigDecimal netAbsSum = BigDecimal.ZERO;
        BigDecimal countApeSum = BigDecimal.ZERO;
        BigDecimal netApeSum = BigDecimal.ZERO;
        int countPositiveDays = 0;
        int netPositiveDays = 0;
        for (int i = start; i < FORECAST_HISTORY_DAYS; i++) {
            long predCount = predictCount(countFit, i);
            BigDecimal predNet = predictNet(netFit, i);
            long actualCount = counts[i];
            BigDecimal actualNet = nets[i];
            BigDecimal countAbs = BigDecimal.valueOf(Math.abs(predCount - actualCount));
            BigDecimal netAbs = predNet.subtract(actualNet).abs();
            countAbsSum = countAbsSum.add(countAbs);
            netAbsSum = netAbsSum.add(netAbs);
            if (actualCount > 0) {
                countApeSum = countApeSum.add(countAbs.divide(BigDecimal.valueOf(actualCount), MC).multiply(HUNDRED));
                countPositiveDays++;
            }
            if (actualNet.compareTo(BigDecimal.ZERO) > 0) {
                netApeSum = netApeSum.add(netAbs.divide(actualNet, MC).multiply(HUNDRED));
                netPositiveDays++;
            }
        }
        BigDecimal days = BigDecimal.valueOf(FORECAST_BACKTEST_DAYS);
        BigDecimal maeCount = countAbsSum.divide(days, 2, RoundingMode.HALF_UP);
        BigDecimal maeNet = netAbsSum.divide(days, 2, RoundingMode.HALF_UP);
        BigDecimal mapeCount = countPositiveDays == 0 ? null
                : countApeSum.divide(BigDecimal.valueOf(countPositiveDays), 2, RoundingMode.HALF_UP);
        BigDecimal mapeNet = netPositiveDays == 0 ? null
                : netApeSum.divide(BigDecimal.valueOf(netPositiveDays), 2, RoundingMode.HALF_UP);
        return new ReportForecastVO.Accuracy(mapeNet, maeNet, mapeCount, maeCount, FORECAST_BACKTEST_DAYS);
    }

    /** 订单量预测：四舍五入到整数，负值截断为 0（非负）。 */
    private static long predictCount(ReportForecastVO.Fit fit, int x) {
        BigDecimal raw = fit.intercept().add(fit.slope().multiply(BigDecimal.valueOf(x)));
        return Math.max(0L, raw.setScale(0, RoundingMode.HALF_UP).longValue());
    }

    /** 净营业额预测：HALF_UP 2 位，负值截断为 0，且不出现 -0.00。 */
    private static BigDecimal predictNet(ReportForecastVO.Fit fit, int x) {
        BigDecimal raw = fit.intercept().add(fit.slope().multiply(BigDecimal.valueOf(x)));
        BigDecimal scaled = raw.setScale(2, RoundingMode.HALF_UP);
        return scaled.signum() <= 0 ? ZERO : scaled;
    }

    /** 拟合系数输出保留 6 位小数（仅展示与断言用；预测计算用全精度）。 */
    private static ReportForecastVO.Fit roundFit(ReportForecastVO.Fit fit) {
        return new ReportForecastVO.Fit(fit.slope().setScale(6, RoundingMode.HALF_UP),
                fit.intercept().setScale(6, RoundingMode.HALF_UP));
    }
}