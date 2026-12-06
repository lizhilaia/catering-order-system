package com.catering.service;

import com.catering.entity.Dish;
import com.catering.entity.DishSku;

import java.math.BigDecimal;
import java.util.List;

/**
 * 价格与售罄算式。后台 {@link DishService} 与顾客端 {@link CustomerDishService} 共用同一份，
 * 避免两处各写一份后对不上——这类偏差表现为「后台看是 20 元、顾客端看是 23 元」，极难被发现。
 * <p>
 * 售罄不落库，由该菜品全部启用规格的库存派生；有规格且全为 0 才算售罄，无规格不算。
 */
public final class DishPricing {

    private DishPricing() {
    }

    /** 售罄 = 有规格且全部规格库存为 0。 */
    public static boolean isSoldOut(List<DishSku> skus) {
        return !skus.isEmpty() && skus.stream().allMatch(sku -> sku.getStock() == null || sku.getStock() == 0);
    }

    /** 最低可售价 = 基础价 + 最小有效加价；无规格时按基础价。 */
    public static BigDecimal minSalePrice(Dish dish, List<DishSku> skus) {
        return skus.stream()
                .map(sku -> salePrice(dish, sku))
                .min(BigDecimal::compareTo)
                .orElse(dish.getPrice() == null ? BigDecimal.ZERO : dish.getPrice());
    }

    /** 单规格售价 = 基础价 + 规格加价。 */
    public static BigDecimal salePrice(Dish dish, DishSku sku) {
        BigDecimal base = dish.getPrice() == null ? BigDecimal.ZERO : dish.getPrice();
        BigDecimal extra = sku.getPriceExtra() == null ? BigDecimal.ZERO : sku.getPriceExtra();
        return base.add(extra);
    }

    /** 单规格是否售罄（库存为 0 或未设置）。 */
    public static boolean isSkuSoldOut(DishSku sku) {
        return sku.getStock() == null || sku.getStock() == 0;
    }
}