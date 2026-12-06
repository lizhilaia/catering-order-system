package com.catering.dto;

import java.math.BigDecimal;

/**
 * 规格视图。salePrice 为该规格的实际售价（基础价 + 加价），soldOut 为 stock == 0。
 */
public record DishSkuVO(
        Long id,
        Long dishId,
        String skuName,
        BigDecimal priceExtra,
        BigDecimal salePrice,
        Integer stock,
        boolean soldOut,
        Integer status,
        Integer sortNo
) {
}