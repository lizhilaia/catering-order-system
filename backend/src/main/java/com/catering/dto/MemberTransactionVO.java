package com.catering.dto;

import com.catering.entity.MemberTransaction;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会员余额流水视图（I-24）。typeLabel 由服务端给出（充值 / 消费 / 退款回补）；
 * amount 恒为正数，balanceAfter 为变动后的余额快照。
 */
public record MemberTransactionVO(
        Long id,
        Integer type,
        String typeLabel,
        BigDecimal amount,
        BigDecimal balanceAfter,
        Long orderId,
        String orderNo,
        String refundNo,
        Long operatorId,
        String operatorName,
        String remark,
        LocalDateTime createdAt
) {

    public static MemberTransactionVO of(MemberTransaction tx, String typeLabel) {
        return new MemberTransactionVO(
                tx.getId(),
                tx.getType(),
                typeLabel,
                tx.getAmount(),
                tx.getBalanceAfter(),
                tx.getOrderId(),
                tx.getOrderNo() == null ? "" : tx.getOrderNo(),
                tx.getRefundNo() == null ? "" : tx.getRefundNo(),
                tx.getOperatorId(),
                tx.getOperatorName() == null ? "" : tx.getOperatorName(),
                tx.getRemark() == null ? "" : tx.getRemark(),
                tx.getCreatedAt());
    }
}
