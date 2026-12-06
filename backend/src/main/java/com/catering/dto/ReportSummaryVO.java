package com.catering.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 统计报表（I-15，任务书 3.4 A-08、4.3、10.2）：一次返回汇总、时段分布、菜品排行与门店明细。
 *
 * <h3>口径（与 README 7.23 一致）</h3>
 * <ul>
 *   <li><b>统计订单集 S</b> = {@code biz_order} 中 {@code deleted=0}、{@code status IN (3,5)}、
 *       {@code settled_at ∈ [from 00:00, to+1 00:00)} 的订单。{@code status=5}（已退款）也纳入：其毛额与退款同时计入，
 *       净额自然为 0；若排除，KPI 的「退款额」会漏统计整单退款。</li>
 *   <li><b>毛营业额</b> = Σ {@code pay_amount}(S)；<b>退款额</b> = Σ {@code refund_record.amount}
 *       （{@code audit_status=1}、按 {@code order_id} 关联 S，<b>按订单归属期</b>归集，与交班按 {@code audit_at} 不同）；
 *       <b>净营业额</b> = 毛 − 退款。</li>
 *   <li><b>待审核退款</b> {@link Kpi#pendingRefundAmount} 只统计 {@code audit_status=0}，<b>不从净额扣减</b>，
 *       用于解释「净额偏高」的原因。</li>
 *   <li><b>订单量</b> = count(S)；<b>已取消</b> {@link Kpi#cancelledCount} 无 {@code settled_at}，
 *       只能按 {@code created_at} 归集，<b>不参与</b>时段恒等式。</li>
 *   <li><b>时段</b>：24 桶（0–23），服务端补零；{@code Σ hours[].revenue = grossRevenue}、
 *       {@code Σ hours[].orderCount = orderCount} 两条恒等式在服务端成立（毛额，不是净额）。</li>
 *   <li><b>菜品金额</b>是折前小计（优惠是整单级、无法分摊到行），因此排行金额合计 ≠ 净营业额，页面必须显示说明。</li>
 * </ul>
 */
public record ReportSummaryVO(
        Scope scope,
        Range range,
        Kpi kpi,
        List<Hour> hours,
        List<DishRow> topDishes,
        List<StoreRow> stores
) {

    /** 查询范围：{@code ALL} = 总部跨店汇总（未传 storeId），{@code STORE} = 单店（下钻或店长本店）。 */
    public record Scope(String mode, Long storeId, String storeName) {
    }

    /** 时间窗（含首尾整天，右开区间在服务端拼接）；{@code days} 为自然日天数。 */
    public record Range(String from, String to, int days) {
    }

    /** 汇总指标；所有金额两位小数，空窗口为 0.00 而不是 null。 */
    public record Kpi(BigDecimal grossRevenue, BigDecimal refundAmount, BigDecimal pendingRefundAmount,
                      BigDecimal netRevenue, BigDecimal discountAmount, long orderCount,
                      long refundedOrderCount, long cancelledCount) {
    }

    /** 时段桶：{@code hour} 0–23；{@code revenue} 为该小时的毛营业额（按 {@code settled_at} 归组）。 */
    public record Hour(int hour, long orderCount, BigDecimal revenue) {
    }

    /** 菜品排行（TOP 10，截断非全量）：按 {@code dish_id} 聚合，名称取快照 {@code MAX(dish_name)}。 */
    public record DishRow(Long dishId, String dishName, long quantity, BigDecimal amount) {
    }

    /** 门店明细（仅 ALL 模式）：列全部门店，零营业补 0，下单/净额/毛额/退款都给。 */
    public record StoreRow(Long storeId, String storeName, BigDecimal grossRevenue, BigDecimal refundAmount,
                           BigDecimal netRevenue, long orderCount) {
    }
}