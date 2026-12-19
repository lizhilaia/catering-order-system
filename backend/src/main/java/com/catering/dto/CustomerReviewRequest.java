package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 顾客提交评价入参：评分必填（1-5 星），内容可选（最多 500 字）。
 */
public record CustomerReviewRequest(
        @NotNull(message = "评分不能为空")
        @Min(value = 1, message = "评分最低 1 星")
        @Max(value = 5, message = "评分最高 5 星")
        Integer rating,

        @Size(max = 500, message = "评价内容不能超过 500 个字符")
        String content
) {
}
