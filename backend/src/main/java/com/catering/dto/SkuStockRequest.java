package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 库存调整入参。I-04 为手工维护，不做预扣；库存为 0 时接口只输出 soldOut 标记。
 */
public record SkuStockRequest(
        @NotNull(message = "库存不能为空")
        @Min(value = 0, message = "库存不能小于 0")
        @Max(value = 999999, message = "库存过大")
        Integer stock
) {
}