package com.catering.dto;

import java.time.LocalDateTime;

/** 顾客端查询本单评价状态：未评价时 reviewed=false，其余字段为 null。 */
public record CustomerReviewStatusVO(
        boolean reviewed,
        Integer rating,
        String content,
        LocalDateTime createdAt
) {
    public static CustomerReviewStatusVO none() {
        return new CustomerReviewStatusVO(false, null, null, null);
    }
}
