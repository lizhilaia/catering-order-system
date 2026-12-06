package com.catering.dto;

import java.math.BigDecimal;

/**
 * 菜品视图。列表与详情共用：
 * <ul>
 *   <li>minPrice 为最低可售价（基础价 + 最小有效加价），priceFrom 表示是否应展示「起」；</li>
 *   <li>soldOut 由该菜品全部启用规格的库存派生（全为 0 即 true），不是库里的独立标记；</li>
 *   <li>列表接口的 skus 为 null，详情接口才返回规格数组。</li>
 * </ul>
 */
public record DishVO(
        Long id,
        Long storeId,
        Long categoryId,
        String categoryName,
        String dishName,
        String imageUrl,
        BigDecimal price,
        String unit,
        String description,
        Integer status,
        String statusLabel,
        Integer sortNo,
        BigDecimal minPrice,
        boolean priceFrom,
        boolean soldOut,
        java.util.List<DishSkuVO> skus
) {
}