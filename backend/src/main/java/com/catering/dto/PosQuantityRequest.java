package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * POS 改数量入参（I-12）：传入<b>目标数量</b>（≥1），不是增量。
 * 要清零请走退菜接口；这样做避免「减到 0」与「退菜」两条语义重叠。
 */
public record PosQuantityRequest(

        @NotNull(message = "数量不能为空")
        @Min(value = 1, message = "数量至少为 1，退菜请使用退菜操作")
        @Max(value = 99, message = "单项数量不能超过 99")
        Integer quantity
) {
}