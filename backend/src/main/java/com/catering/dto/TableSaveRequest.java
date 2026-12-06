package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 桌台新增与修改的入参。不含 status——桌台状态由开台/下单/结账/清台写入，接口不接受状态入参。
 */
public record TableSaveRequest(
        @NotBlank(message = "桌号不能为空")
        @Pattern(regexp = "^[A-Za-z0-9-]{1,16}$", message = "桌号只能是 1-16 位字母、数字或中划线")
        String tableNo,

        @Size(max = 32, message = "区域不能超过 32 个字符")
        String area,

        @NotNull(message = "容纳人数不能为空")
        @Min(value = 1, message = "容纳人数至少为 1")
        @Max(value = 99, message = "容纳人数最多为 99")
        Integer seats
) {
}