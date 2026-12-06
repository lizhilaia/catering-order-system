package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.AuthUserVO;
import com.catering.dto.LoginRequest;
import com.catering.dto.LoginResponse;
import com.catering.security.JwtUtil;
import com.catering.security.LoginUser;
import com.catering.security.UserContext;
import com.catering.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口。认证不属于某一端，是四端共用的公共入口（任务书 6.2：与端前缀并列）。
 * 登录公开，其余需要 Authorization: Bearer &lt;token&gt;。
 * 错误响应按统一契约标注：401 未登录、403 越权、400 业务拒绝、500 服务异常。
 */
@Tag(name = "认证", description = "登录、当前用户、退出（四端共用公共入口）")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final JwtUtil jwtUtil;

    @Operation(summary = "登录", description = "用户名 + 口令换取令牌，有效期 12 小时。口令错误或账号停用统一返回 4005。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "登录成功，返回 token、有效期与用户信息"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）或账号口令错误 / 账号停用（4005）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        LoginUser loginUser = userService.authenticate(request.getUsername(), request.getPassword());
        String token = jwtUtil.generate(loginUser);
        return Result.success(new LoginResponse(
                token, jwtUtil.getExpireSeconds(), jwtUtil.expiresAtMillis(), userService.toVO(loginUser)));
    }

    @Operation(summary = "当前用户", description = "返回当前账号、角色、门店与权限，用于刷新页面恢复状态。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/me")
    public Result<AuthUserVO> me() {
        return Result.success(userService.toVO(UserContext.require()));
    }

    @Operation(summary = "退出登录", description = "无服务端会话，仅作语义占位，前端清除本地令牌。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "退出成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/logout")
    public Result<Void> logout() {
        return Result.success();
    }
}