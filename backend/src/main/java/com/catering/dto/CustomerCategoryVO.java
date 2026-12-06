package com.catering.dto;

/**
 * 顾客端分类视图。只给 id 与名称：tab 只需要这两样，排序由服务端定，前端不得重排。
 */
public record CustomerCategoryVO(Long id, String categoryName) {
}