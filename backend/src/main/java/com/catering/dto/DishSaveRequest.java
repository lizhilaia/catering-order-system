package com.catering.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 菜品全量保存入参（新增与修改共用）。skus 至少一条，单规格也须显式建一条「标准」加价 0。
 * <p>
 * status 不在此处：上下架走独立的 PATCH 接口，避免「改价格时顺手把下架菜上架」。
 */
public record DishSaveRequest(
        @NotNull(message = "分类不能为空")
        Long categoryId,

        @NotBlank(message = "菜品名称不能为空")
        @Size(max = 64, message = "菜品名称不能超过 64 个字符")
        String dishName,

        @Size(max = 255, message = "图片地址不能超过 255 个字符")
        String imageUrl,

        @NotNull(message = "基础价格不能为空")
        @DecimalMin(value = "0.00", message = "基础价格不能小于 0")
        @DecimalMax(value = "999999.99", message = "基础价格过大")
        @Digits(integer = 8, fraction = 2, message = "基础价格最多两位小数")
        BigDecimal price,

        @Size(max = 16, message = "单位不能超过 16 个字符")
        String unit,

        @Size(max = 255, message = "菜品简介不能超过 255 个字符")
        String description,

        @Min(value = 0, message = "排序号不能小于 0")
        @Max(value = 9999, message = "排序号不能大于 9999")
        Integer sortNo,

        @NotEmpty(message = "至少需要一条规格")
        @Size(max = 20, message = "规格最多 20 条")
        List<DishSkuSaveRequest> skus
) {
}