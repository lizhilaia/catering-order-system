package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.PaymentCallbackRequest;
import com.catering.dto.PaymentCallbackVO;
import com.catering.service.PosOrderService;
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
 * 模拟支付回调（公开端点，以 HMAC 签名鉴权，不依赖员工/访客令牌）。
 * <p>
 * 只模拟第三方支付通道的异步回调，不接真实资金通道：
 * 验签（payNo + timestamp 的 HMAC-SHA256）→ 时间戳窗口 → 状态机（仅订单已出餐且支付单待支付可推进）
 * → 幂等（已支付/订单已结账重复回调返回 200 当前状态）。
 */
@Tag(name = "支付回调（模拟）", description = "模拟支付回调：签名校验 + 时间戳窗口 + 幂等 + 状态机（不接真实支付通道）")
@RestController
@RequestMapping("/api/pay/callback")
@RequiredArgsConstructor
public class PayCallbackController {

    private final PosOrderService posOrderService;

    @Operation(summary = "模拟支付回调",
            description = "入参 payNo + timestamp（毫秒时间戳）+ sign = Base64Url(HMAC-SHA256(\"payNo|timestamp\", 密钥))。"
                    + "订单已出餐且支付单待支付时置支付单已支付、订单已结账、桌台待清台；"
                    + "重复回调返回 200 当前状态；签名错误 403；时间戳超窗 4001；支付单已关闭或订单状态不允许 4004。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "回调处理成功，或幂等重复回调返回当前状态"),
            @ApiResponse(responseCode = "400", description = "参数缺失 / 时间戳超出窗口（4001），或支付单已关闭 / 订单状态不允许 / 支付单已关闭（4004）"),
            @ApiResponse(responseCode = "403", description = "回调签名校验失败（403）"),
            @ApiResponse(responseCode = "404", description = "支付单或订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/mock")
    public Result<PaymentCallbackVO> mock(@Valid @RequestBody PaymentCallbackRequest request) {
        return Result.success(posOrderService.mockCallback(request.payNo(), request.timestamp(), request.sign()));
    }
}
