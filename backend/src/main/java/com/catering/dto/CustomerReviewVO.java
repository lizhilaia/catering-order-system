package com.catering.dto;

import java.time.LocalDateTime;

/** 顾客端评价结果：只回本单的评价字段，不含门店/桌台主键。 */
public record CustomerReviewVO(
        String orderNo,
        Integer rating,
        String content,
        LocalDateTime createdAt
) {
}
