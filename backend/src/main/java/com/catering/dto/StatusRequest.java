package com.catering.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 通用启停入参。status：1 启用/上架，0 禁用/下架。
 */
public record StatusRequest(
        @NotNull(message = "状态不能为空")
        Integer status
) {
}