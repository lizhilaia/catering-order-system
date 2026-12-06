package com.catering.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/** POS 加菜入参（I-12）：只追加明细，金额由服务端重算。 */
public record PosAddItemsRequest(

        @NotEmpty(message = "加菜明细不能为空")
        @Size(max = 50, message = "一次最多加 50 行明细")
        @Valid
        List<CustomerOrderCreateRequest.Item> items
) {
}