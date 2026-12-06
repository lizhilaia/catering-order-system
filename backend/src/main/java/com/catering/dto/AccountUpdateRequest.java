package com.catering.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 修改员工账号入参（M-02）。
 *
 * <p><b>username 与 storeId 不在入参里</b>：用户名是登录凭据与日志定位键，门店是账号归属，
 * 两者创建后都不可改（跨店转移会让历史操作日志与订单归属错位）。
 *
 * <p>停用与启用也走这个接口（status 是必填字段），没有单独的 disable / enable 端点。
 */
public record AccountUpdateRequest(

        @NotBlank(message = "姓名不能为空")
        @Size(max = 64, message = "姓名不能超过 64 个字符")
        String realName,

        @Size(max = 20, message = "手机号不能超过 20 个字符")
        String phone,

        @NotBlank(message = "角色不能为空")
        String roleCode,

        @NotNull(message = "状态不能为空")
        @Min(value = 0, message = "状态只能是 0（停用）或 1（启用）")
        @Max(value = 1, message = "状态只能是 0（停用）或 1（启用）")
        Integer status
) {
}