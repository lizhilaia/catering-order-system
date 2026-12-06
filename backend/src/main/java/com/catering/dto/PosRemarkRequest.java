package com.catering.dto;

import jakarta.validation.constraints.Size;

/** POS 改整单备注入参（I-12）。空串表示清空备注。 */
public record PosRemarkRequest(

        @Size(max = 255, message = "整单备注不能超过 255 个字符")
        String remark
) {
}