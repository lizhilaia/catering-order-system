package com.catering.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 交班报表打印上报（I-14）：只接受 I-13 同一套可观测三态
 * {@code PRINTED} / {@code BLOCKED} / {@code ERROR}。
 * 打印记录 = 前端上报的「已发起打印」，不是出纸凭证。
 */
public record PrintLogRequest(
        @NotBlank(message = "打印结果不能为空")
        String result
) {
}