package com.catering.dto;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;

/**
 * POS 结算入参（I-12）。金额不在入参里：前端传的只有支付方式与优惠选项，金额一律服务端重算。
 *
 * @param method       1 微信 2 支付宝 3 现金 4 银行卡 5 会员储值（I-24，扣会员余额、即时到账）；微信/支付宝走模拟支付单 + 轮询
 * @param discountRate 整单折扣率 (0,1]，0.95 表示 95 折；缺省 1（不打折）
 * @param giftItemIds  赠送明细主键；仅店长及以上可用，金额计入折扣额度
 * @param roundOff     是否抹零（向下取整到元，差额 ≤ 1.00 元并计入折扣额度）
 * @param memberId     会员主键（I-24）：method=5 时必填，否则 4001「请选择会员」；method≠5 时忽略
 */
public record PosSettleRequest(

        @NotNull(message = "支付方式不能为空")
        Integer method,

        BigDecimal discountRate,

        List<Long> giftItemIds,

        Boolean roundOff,

        Long memberId
) {
}