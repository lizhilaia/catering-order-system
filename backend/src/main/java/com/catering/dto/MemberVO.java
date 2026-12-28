package com.catering.dto;

import com.catering.entity.Member;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会员视图（I-24 后台会员管理）。statusLabel 由服务端给出，前端不推断。
 */
public record MemberVO(
        Long id,
        Long storeId,
        String storeName,
        String phone,
        String name,
        BigDecimal balance,
        BigDecimal totalRecharge,
        BigDecimal totalPay,
        Integer status,
        String statusLabel,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {

    public static String statusLabel(Integer status) {
        return Integer.valueOf(1).equals(status) ? "正常" : "停用";
    }

    public static MemberVO of(Member member, String storeName) {
        return new MemberVO(
                member.getId(),
                member.getStoreId(),
                storeName == null ? "" : storeName,
                member.getPhone(),
                member.getName(),
                member.getBalance(),
                member.getTotalRecharge(),
                member.getTotalPay(),
                member.getStatus(),
                statusLabel(member.getStatus()),
                member.getCreatedAt(),
                member.getUpdatedAt());
    }
}
