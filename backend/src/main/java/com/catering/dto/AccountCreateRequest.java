package com.catering.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 新增员工账号入参（M-02）。
 *
 * <p>用户名创建后不可修改（登录凭据与操作日志都靠它定位），所以没有对应的修改字段。
 * 口令规则与前端一致：8~32 位且同时含字母与数字；服务端为准，前端校验只为即时反馈。
 *
 * <p>门店不是 body 字段：新建接口的门店一律走 query 参数 {@code ?storeId=}（总部必传，店长忽略），
 * 由 Controller 的 {@code @RequestParam} 接收。这里不放 storeId，避免让人以为 body 里传了也算数。
 */
public record AccountCreateRequest(

        @NotBlank(message = "用户名不能为空")
        @Pattern(regexp = "^[A-Za-z0-9_]{4,32}$", message = "用户名须为 4~32 位字母、数字或下划线")
        String username,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 32, message = "密码长度须为 8~32 位")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,32}$", message = "密码须同时包含字母与数字")
        String password,

        @NotBlank(message = "姓名不能为空")
        @Size(max = 64, message = "姓名不能超过 64 个字符")
        String realName,

        @Size(max = 20, message = "手机号不能超过 20 个字符")
        String phone,

        @NotBlank(message = "角色不能为空")
        String roleCode
) {
}