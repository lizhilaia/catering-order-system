package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.LastSettledOrderVO;
import com.catering.dto.PosReceiptVO;
import com.catering.dto.ReceiptLogRequest;
import com.catering.dto.ReceiptLogVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosReceiptService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POS 小票与打印记录（I-13，任务书 P-07、4.6）。
 *
 * <h3>口径</h3>
 * 统一 {@code order:settle} 权限；门店只从令牌取，带 {@code storeId} 参数或 {@code X-Store-Id} 头一律 4001；
 * 总部 403；他店 403、不存在 404；只有已结账订单（status=3）可打印，否则 4004。
 * 打印记录写 {@code operation_log}，不建新表、不改 schema；重打不生成支付记录、不改订单状态。
 */
@Tag(name = "收银台小票", description = "小票数据、打印记录与补打入口（I-13）")
@RestController
@RequestMapping("/api/pos")
@RequiredArgsConstructor
public class PosReceiptController {

    private final PosReceiptService posReceiptService;

    @Operation(summary = "小票数据", description = "服务端组装 58mm 小票字段；只允许已结账订单（3）；只读，预览不计打印次数。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "带 storeId 参数或头（4001）/ 订单未结账（4004）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部 / 他店（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）")
    })
    @GetMapping("/order/{orderId}/receipt")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<PosReceiptVO> receipt(@PathVariable Long orderId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posReceiptService.receipt(UserContext.require(), orderId));
    }

    @Operation(summary = "记录打印结果",
            description = "可观测三态：PRINTED（beforeprint 已触发）/ BLOCKED（疑似被拦截）/ ERROR（JS 异常）。"
                    + "第 1 次记「打印小票」，之后记「重打小票」；不生成支付记录、不改订单状态。")
    @PostMapping("/order/{orderId}/receipt/log")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<ReceiptLogVO> log(@PathVariable Long orderId,
                                    @Valid @RequestBody ReceiptLogRequest body,
                                    HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posReceiptService.log(UserContext.require(), orderId, body.result()));
    }

    @Operation(summary = "桌台最近已结账订单", description = "补打入口用；只返回 orderId / orderNo / settledAt。")
    @GetMapping("/order/table/{tableId}/last-settled")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<LastSettledOrderVO> lastSettled(@PathVariable Long tableId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posReceiptService.lastSettled(UserContext.require(), tableId));
    }

    /** 门店标识只认令牌。带了 storeId 参数（或 X-Store-Id 头）一律 4001，与 KDS / I-11 / I-12 同句。 */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}