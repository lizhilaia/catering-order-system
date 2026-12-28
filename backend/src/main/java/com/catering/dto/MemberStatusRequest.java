package com.catering.dto;

/**
 * 会员停用与启用入参（I-24）。status：1 正常、0 停用。
 */
public record MemberStatusRequest(
        Integer status
) {
}
