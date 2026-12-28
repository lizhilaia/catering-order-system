package com.catering.dto;

import java.math.BigDecimal;

/**
 * 会员模拟充值入参（I-24）。金额 0.01–50000.00，最多两位小数；不接真实支付通道。
 */
public record MemberRechargeRequest(
        BigDecimal amount
) {
}
