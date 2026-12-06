package com.catering.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 顾客端下单入参。
 * <p>
 * <b>刻意不含任何金额字段</b>：单价、小计、合计一律由服务端按库内价格重算。
 * 请求体里若夹带 price/totalAmount 之类的字段，Jackson 会直接忽略——不是「校验后采信」，
 * 而是根本没有对应的接收位置，杜绝「前端改价」这类越权。
 * <p>
 * idempotentKey 必填且 ≤64 字符：库上是唯一索引 uk_order_idempotent，空串会与下一次提交互撞，
 * 所以由接口层先挡掉。它由前端每次结算生成一次，失败重试复用同一个值。
 */
public record CustomerOrderCreateRequest(

        @NotBlank(message = "幂等键不能为空")
        @Size(max = 64, message = "幂等键不能超过 64 个字符")
        String idempotentKey,

        @NotEmpty(message = "订单明细不能为空")
        @Size(max = 50, message = "一次最多提交 50 行明细")
        @Valid
        List<Item> items,

        @Size(max = 255, message = "整单备注不能超过 255 个字符")
        String remark
) {

    /**
     * 一行明细。skuId 可空：单规格菜品由服务端自动选中唯一规格，多规格菜品缺 skuId 返回 4001「请选择规格」，
     * 无规格菜品按基础价成交（订单明细 sku_id=0）。
     */
    public record Item(
            @NotNull(message = "菜品不能为空")
            Long dishId,

            Long skuId,

            @NotNull(message = "数量不能为空")
            @Min(value = 1, message = "数量至少为 1")
            @Max(value = 99, message = "单项数量不能超过 99")
            Integer quantity,

            @Size(max = 255, message = "菜品备注不能超过 255 个字符")
            String remark
    ) {
    }
}
