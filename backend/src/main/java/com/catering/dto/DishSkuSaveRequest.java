package com.catering.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 规格保存入参。id 为空表示新增，非空表示更新既有规格（全量保存时按 id 匹配）。
 * priceExtra 为加价，叠加在菜品基础价上；两位小数、不小于 0。
 */
public record DishSkuSaveRequest(
        Long id,

        @NotBlank(message = "规格名称不能为空")
        @Size(max = 64, message = "规格名称不能超过 64 个字符")
        String skuName,

        @NotNull(message = "规格加价不能为空")
        @DecimalMin(value = "0.00", message = "规格加价不能小于 0")
        @DecimalMax(value = "999999.99", message = "规格加价过大")
        @Digits(integer = 8, fraction = 2, message = "规格加价最多两位小数")
        BigDecimal priceExtra,

        @NotNull(message = "库存不能为空")
        @Min(value = 0, message = "库存不能小于 0")
        @Max(value = 999999, message = "库存过大")
        Integer stock,

        @Min(value = 0, message = "排序号不能小于 0")
        @Max(value = 9999, message = "排序号不能大于 9999")
        Integer sortNo
) {
}