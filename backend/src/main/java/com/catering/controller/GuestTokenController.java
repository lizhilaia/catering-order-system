package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.GuestTokenRequest;
import com.catering.dto.GuestTokenVO;
import com.catering.service.GuestTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 顾客端入店入口：以二维码签名换访客令牌。公开端点（已在 {@code AuthenticationFilter.PUBLIC_ENDPOINTS}
 * 登记），是顾客端唯一不携带令牌的接口。
 * <p>
 * 不挂 {@code GuestScopeInterceptor}：此时还没有令牌，要求上下文会永远 403。WebConfig 已把它
 * 从顾客端拦截器的排除清单里去掉，因此它也不校验 storeId 传参——storeId 在这里是待验证的扫码参数。
 */
@Tag(name = "顾客端-入店", description = "扫码换访客令牌（I-05，公开端点）")
@RestController
@RequestMapping("/api/customer")
@RequiredArgsConstructor
public class GuestTokenController {

    private final GuestTokenService guestTokenService;

    @Operation(summary = "扫码换访客令牌",
            description = "校验 sig = Base64Url(HMAC-SHA256(\"storeId|tableId\", QR_SIGN_SECRET))。"
                    + "签名错、门店或桌台不存在统一 4001「二维码无效或已失效」，不区分原因以防探测；"
                    + "签名通过后，桌台状态 3/4 返回 4002「桌台不可用，请联系服务员」，门店停用返回 "
                    + "4002「门店暂停营业，请联系服务员」。签发 30 分钟、scope=guest、绑定 storeId 与 tableId 的令牌。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "签发成功，返回 token、expiresAt、门店与桌台信息"),
            @ApiResponse(responseCode = "400", description = "签名无效 / 门店或桌台不存在（4001），"
                    + "或桌台不可用 / 门店停用（4002）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/guest-token")
    public Result<GuestTokenVO> issue(@Valid @RequestBody GuestTokenRequest request) {
        return Result.success(guestTokenService.issue(request.storeId(), request.tableId(), request.sig()));
    }
}