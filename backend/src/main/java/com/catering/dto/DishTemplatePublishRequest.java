package com.catering.dto;

import java.util.List;

/**
 * 总部菜库下发入参：storeIds 为要下发的门店主键列表；defaultStock 为新建规格的默认库存（缺省 100）。
 * 已存在的门店菜品/规格保留门店自己的库存与上下架状态，只覆盖模板来源的名字、分类、价格与排序。
 */
public record DishTemplatePublishRequest(
        List<Long> storeIds,
        Integer defaultStock
) {
}
