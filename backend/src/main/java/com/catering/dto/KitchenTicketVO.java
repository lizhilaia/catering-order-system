package com.catering.dto;

import java.util.List;

/**
 * 后厨制作单：服务端组装，前端只渲染 80mm 模板。
 * 制作单不展示金额，只给菜品、规格、数量与备注，供后厨按单制作。
 */
public record KitchenTicketVO(
        String storeName,
        String tableNo,
        String orderNo,
        String createdAt,
        String printedAt,
        List<Item> items,
        String remark,
        int printCount
) {
    public record Item(
            Long id,
            String dishName,
            String skuName,
            Integer quantity,
            String remark
    ) {
    }
}
