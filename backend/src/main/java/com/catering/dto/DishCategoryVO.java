package com.catering.dto;

/**
 * 分类视图。dishCount 为未删除菜品数，供后台判断「删除/停用前先处理菜品」。
 */
public record DishCategoryVO(Long id, Long storeId, String categoryName, Integer sortNo,
                             Integer status, String statusLabel, Long dishCount) {
}