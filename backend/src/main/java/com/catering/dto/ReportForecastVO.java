package com.catering.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 销量预测（I-23）：近 14 个自然日的历史日序列 → 未来 {@code horizonDays} 天的订单量与净营业额预测。
 *
 * <h3>口径（与 README 7.26 一致；复用 I-15 的统计订单集 S）</h3>
 * <ul>
 *   <li><b>历史窗口</b>：固定近 14 个自然日（含今日），{@code [今日-13 00:00, 明日 00:00)} 右开；</li>
 *   <li><b>日聚合</b>：{@code orderCount = count(S)}，{@code netRevenue = Σ pay_amount(S) − 已通过退款}
 *       （退款按订单归属期，与 7.23.2 一致）；缺数据日补 0；</li>
 *   <li><b>有效历史天数</b> = 窗口内 {@code orderCount > 0} 的天数；&lt; 3 或全 0 → {@code insufficient=true}、
 *       {@code forecast} 全 0、{@code accuracy=null}，仍返回 200；</li>
 *   <li><b>算法</b>：最小二乘线性回归，x 轴以窗口首日（今日-13）为 0、今日为 13、明天为 14；
 *       回测用前 11 天（x=0..10）拟合预测 x=11..13 对比真实值，最终预测用全部 14 天拟合外推 x=14 起；</li>
 *   <li><b>截断</b>：订单量 {@code max(0, 四舍五入)}、净营业额 {@code max(0, HALF_UP 2 位)}，不出现 {@code -0.00}；</li>
 *   <li><b>回测误差</b>（留出最近 3 天，{@code sampleDays} 固定 3）：MAE 在 3 个验证日全量计算（缺数据日 actual 按 0）；
 *       MAPE 只计 actual &gt; 0 的验证日，某指标无正样本时该指标 mape 单独为 {@code null}（不是整个 accuracy 为 null）；
 *       MAPE 返回百分数数值（如 12.34 表示 12.34%，2 位小数），MAE 用原单位（元 / 单，2 位小数）。</li>
 * </ul>
 */
public record ReportForecastVO(
        ReportSummaryVO.Scope scope,
        int historyDays,
        int horizonDays,
        List<Day> history,
        List<Day> forecast,
        Model model,
        Accuracy accuracy,
        boolean insufficient
) {

    /** 单日指标：金额两位小数，空日补 0（{@code 0.00} 而非 null）。 */
    public record Day(String date, long orderCount, BigDecimal netRevenue) {
    }

    /** 线性拟合结果（斜率 b、截距 a）；展示时保留 6 位小数，预测计算用全精度。 */
    public record Fit(BigDecimal slope, BigDecimal intercept) {
    }

    /** 算法参数与两套拟合系数（insufficient 时各 Fit 为 null）。 */
    public record Params(int historyDays, int xOriginOffset, int backtestFitDays, int backtestHoldoutDays,
                         int minValidDays, Fit orderCountAllFit, Fit orderCountBacktestFit,
                         Fit netRevenueAllFit, Fit netRevenueBacktestFit) {
    }

    /** 算法名、一句话说明与可解释参数。 */
    public record Model(String name, String description, Params params) {
    }

    /**
     * 回测误差；{@code insufficient=true} 时整个对象为 {@code null}。
     * {@code mape*} 为百分数数值（2 位小数），无正样本时为 {@code null}；{@code mae*} 为原单位（元 / 单）。
     */
    public record Accuracy(BigDecimal mapeNetRevenue, BigDecimal maeNetRevenue,
                           BigDecimal mapeOrderCount, BigDecimal maeOrderCount, int sampleDays) {
    }
}
