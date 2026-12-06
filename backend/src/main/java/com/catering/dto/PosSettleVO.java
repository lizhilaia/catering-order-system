package com.catering.dto;

/**
 * POS 结算结果（I-12）：订单最新详情 + 本次支付记录 + 桌台最新状态。
 * <p>
 * 微信/支付宝时 {@code payment.status=0}（待支付），订单仍是 2、桌台仍是 3；
 * 现金/银行卡时 {@code payment.status=1}（已支付），订单已 3，末单时桌台为 4。
 */
public record PosSettleVO(
        PosOrderDetailVO order,
        PosPaymentVO payment,
        Integer tableStatus,
        String tableStatusLabel
) {
}