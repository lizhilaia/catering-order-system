package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 门店停用与启用入参。businessStatus：1 营业中、0 已停业。
 */
public record StoreStatusRequest(
        @NotNull(message = "营业状态不能为空")
        @Min(value = 0, message = "营业状态只能是 0 或 1")
        @Max(value = 1, message = "营业状态只能是 0 或 1")
        Integer businessStatus
) {
}