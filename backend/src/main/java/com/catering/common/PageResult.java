package com.catering.common;

import java.util.List;

/**
 * 分页对象，作为 Result.data 时包含列表、总数、页码与页长。
 */
public record PageResult<T>(List<T> list, long total, long pageNum, long pageSize) {

    public static <T> PageResult<T> of(List<T> list, long total, long pageNum, long pageSize) {
        return new PageResult<>(list, total, pageNum, pageSize);
    }
}