package com.catering.dto;

import com.catering.entity.Member;

import java.math.BigDecimal;

/**
 * 收银台选会员结果（I-24，{@code GET /api/pos/member/lookup}）：仅本店启用会员，最多 10 条。
 */
public record MemberLookupVO(
        Long id,
        String name,
        String phone,
        BigDecimal balance
) {

    public static MemberLookupVO of(Member member) {
        return new MemberLookupVO(member.getId(), member.getName(), member.getPhone(), member.getBalance());
    }
}
