package com.catering.dto;

import java.time.LocalDateTime;

/** 后台评价列表行。 */
public record AdminReviewRowVO(
        Long id,
        Long orderId,
        String orderNo,
        String tableNo,
        Integer rating,
        String content,
        LocalDateTime createdAt
) {
}
