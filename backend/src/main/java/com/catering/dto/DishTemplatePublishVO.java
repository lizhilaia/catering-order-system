package com.catering.dto;

import java.util.List;

/** 总部菜库下发结果：按门店给出新增与更新的数量。 */
public record DishTemplatePublishVO(
        List<StoreResult> results
) {
    public record StoreResult(
            Long storeId,
            String storeName,
            int categoriesCreated,
            int categoriesUpdated,
            int dishesCreated,
            int dishesUpdated,
            int skusCreated,
            int skusUpdated
    ) {
    }
}
