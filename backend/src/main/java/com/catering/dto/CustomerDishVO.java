package com.catering.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 顾客端菜品视图，列表与详情共用。
 * <p>
 * 只含顾客看得到与需要看的字段：名称、图片相对 URL、描述、单位、最低可售价与「起」标记、分类、售罄。
 * <b>不含</b>库存数值、成本、创建人、排序权重、上下架状态等运营字段——这些下发给顾客既是多余信息，
 * 也会让前端误用（例如按 sortNo 自行重排，破坏服务端排序）。
 * <p>
 * {@code skus} 只在详情接口返回，列表恒为 null：整店菜单一次返回，塞满规格会让响应体成倍变大。
 * 规格仅作展示与选择使用（id、名称、已叠加基础价的售价、是否售罄），不带库存数值。
 * <p>
 * {@code id} 是 I-06 下单必需：提交订单要引用 skuId，而 I-05 的只读规格里没有它能引用的主键。
 */
public record CustomerDishVO(
        Long id,
        String dishName,
        String imageUrl,
        String description,
        String unit,
        BigDecimal minPrice,
        boolean priceFrom,
        Long categoryId,
        String categoryName,
        boolean soldOut,
        List<CustomerSkuVO> skus
) {

    /** 顾客端规格：下单时必须引用的主键 + 展示字段，不含库存数值与加价明细。 */
    public record CustomerSkuVO(Long id, String specName, BigDecimal price, boolean soldOut) {
    }
}