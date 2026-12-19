package com.catering.dto;

import jakarta.validation.constraints.NotBlank;

/** 后厨制作单打印结果上报：可观测三态 PRINTED / BLOCKED / ERROR，与 POS 小票同一口径。 */
public record KitchenTicketLogRequest(
        @NotBlank(message = "打印结果不能为空")
        String result
) {
}
