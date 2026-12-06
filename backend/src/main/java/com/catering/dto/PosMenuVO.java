package com.catering.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * POS 点菜菜单（I-12）：本店在售分类 + 菜品 + 规格。
 * <p>
 * 复用顾客端的可见性与定价口径（{@code CustomerDishService}），只额外补齐规格列表：
 * 规格一次性批量查询，不按菜品逐个查（无 N+1）。前端只渲染，不重排、不推导售罄。
 */
public record PosMenuVO(List<CustomerCategoryVO> categories, List<Dish> dishes) {

    /** 菜品（含规格）；id 是下单必须引用的主键。 */
    public record Dish(Long id, String dishName, String unit, BigDecimal minPrice, boolean priceFrom,
                       Long categoryId, String categoryName, boolean soldOut, List<Sku> skus) {
    }

    /** 规格：id、名称、已含基础价的售价、是否售罄。 */
    public record Sku(Long id, String specName, BigDecimal price, boolean soldOut) {
    }
}