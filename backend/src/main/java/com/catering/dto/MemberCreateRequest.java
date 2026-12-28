package com.catering.dto;

/**
 * 会员开卡入参（I-24）。手机号 11 位 {@code ^1[3-9]\d{9}$}、姓名 1–32 字符；
 * 开卡余额固定 0，不自动充值（充值走单独接口）。
 */
public record MemberCreateRequest(
        String phone,
        String name
) {
}
