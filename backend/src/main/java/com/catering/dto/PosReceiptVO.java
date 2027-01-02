package com.catering.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * POS 小票数据（I-13，任务书 4.6 表13）：服务端组装，前端只渲染模板。
 *
 * <h3>字段来源（逐项对应 doc1 4.6）</h3>
 * <ul>
 *   <li>门店 = {@code store.store_name}；桌号 = {@code biz_order.table_no}；订单编号 = {@code biz_order.order_no}；</li>
 *   <li>下单/结账/打印时间一律由服务端格式化为 {@code yyyy-MM-dd HH:mm:ss} 字符串，前端不再加工；</li>
 *   <li>明细只含有效行（{@code order_item.status != 3} 已退不显示）；</li>
 *   <li>合计/优惠/应收 = {@code total_amount / discount_amount / pay_amount}；</li>
 *   <li>支付方式取 {@code payment_record.status=1} 的最新一条，{@link #mockPayment} 标注微信/支付宝为模拟支付；</li>
 *   <li>收银员 = 支付记录操作人姓名（含软删账号）→ 用户名 → 当前令牌姓名/用户名 → 「未知」；</li>
 *   <li>{@link #printCount} = 已完成的打印/重打日志条数（<b>不含本次</b>），页脚显示「第 printCount+1 次打印」。
 *       注意与 {@link ReceiptLogVO#printCount} 区分：日志接口返回的是<b>含本次</b>的累计次数，
 *       前端首次用「本字段 + 1」，重打后用日志返回原值。</li>
 *   <li>I-25 会员储值小票：仅支付方式为 5（会员储值）时，{@link #memberPhoneMasked} 取本单消费流水
 *       对应会员的手机号掩码（11 位 → 前 3 + {@code ****} + 后 4，其他非空 → {@code ****}），
 *       {@link #memberBalanceAfter} 取消费流水的 {@code balance_after}（该笔消费后的余额快照）；
 *       非储值支付或流水/会员缺失时对应字段为 null（只读预览不强一致阻断）。</li>
 * </ul>
 */
public record PosReceiptVO(
        String storeName,
        String tableNo,
        String orderNo,
        String createdAt,
        String settledAt,
        List<Item> items,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        BigDecimal payAmount,
        Integer paymentMethod,
        String paymentMethodLabel,
        boolean mockPayment,
        String cashier,
        String printedAt,
        int printCount,
        String memberPhoneMasked,
        BigDecimal memberBalanceAfter
) {

    /** 有效明细行（已退不出现）。 */
    public record Item(
            Long id,
            String dishName,
            String skuName,
            Integer quantity,
            BigDecimal price,
            BigDecimal amount
    ) {
    }
}