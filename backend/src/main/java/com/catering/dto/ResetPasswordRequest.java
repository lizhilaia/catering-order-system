package com.catering.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 重置密码入参（M-02）。口令规则与新增一致：8~32 位且同时含字母与数字。
 *
 * <p>响应体固定返回空 data，**不回显任何口令**；操作日志只记「重置密码」与目标账号，
 * 明文与哈希都不进日志。
 */
public record ResetPasswordRequest(

        @NotBlank(message = "新密码不能为空")
        @Size(min = 8, max = 32, message = "密码长度须为 8~32 位")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,32}$", message = "密码须同时包含字母与数字")
        String newPassword
) {
}