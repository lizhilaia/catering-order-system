package com.catering.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 门店新增与修改的入参。修改时 storeCode 不参与更新——它决定订单号前缀，一经创建不可改。
 */
public record StoreSaveRequest(
        @NotBlank(message = "门店编码不能为空")
        @Pattern(regexp = "^[A-Za-z0-9_-]{1,16}$", message = "门店编码只能是 1-16 位字母、数字、下划线或中划线")
        String storeCode,

        @NotBlank(message = "门店名称不能为空")
        @Size(max = 64, message = "门店名称不能超过 64 个字符")
        String storeName,

        @Size(max = 255, message = "地址不能超过 255 个字符")
        String address,

        @Size(max = 20, message = "电话不能超过 20 个字符")
        String phone
) {
}