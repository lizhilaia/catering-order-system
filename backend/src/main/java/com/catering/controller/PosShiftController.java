package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.PrintLogRequest;
import com.catering.dto.ShiftReportVO;
import com.catering.dto.ShiftVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosShiftService;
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
 * POS 交班对账（I-14，任务书 P-09、7.5）。
 *
 * <h3>权限与门店</h3>
 * 统一复用 {@code order:settle}（不为交班新增权限码）；门店只从令牌取，
 * 带 storeId 参数或头一律 4001（order:settle 已在拦截器豁免清单中）。
 */
@Tag(name = "收银台交班", description = "开班、交班、班次报表与打印记录（I-14）")
@RestController
@RequestMapping("/api/pos/shift")
@RequiredArgsConstructor
public class PosShiftController {

    private final PosShiftService posShiftService;

    @Operation(summary = "开班", description = "同一收银员同时只能有一个进行中班次；已有则 4004。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "开班成功"),
            @ApiResponse(responseCode = "400", description = "订单状态（4004）/ 带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部（403）")
    })
    @PostMapping("/open")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<ShiftVO> open(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posShiftService.open(UserContext.require()));
    }

    @Operation(summary = "交班", description = "汇总落库后，用独立新事务重新查库核对；差异只 warn，不让交班失败。")
    @PostMapping("/close")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<ShiftReportVO> close(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posShiftService.close(UserContext.require()));
    }

    @Operation(summary = "当前班次", description = "返回进行中班次与实时汇总；没有进行中班次时 data 为 null。")
    @GetMapping("/current")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<ShiftReportVO> current(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posShiftService.current(UserContext.require()));
    }

    @Operation(summary = "班次报表", description = "班次信息 + 按支付方式分类汇总 + 与支付记录的核对结果。")
    @GetMapping("/{shiftId}")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<ShiftReportVO> byId(@PathVariable Long shiftId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posShiftService.byId(UserContext.require(), shiftId));
    }

    @Operation(summary = "打印交班报表上报", description = "复用 I-13 三态 PRINTED / BLOCKED / ERROR；"
            + "打印记录是「已发起打印」，不是出纸凭证。")
    @PostMapping("/{shiftId}/print-log")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<Void> printLog(@PathVariable Long shiftId,
                                 @Valid @RequestBody PrintLogRequest body,
                                 HttpServletRequest request) {
        assertNoStoreId(request);
        posShiftService.printLog(UserContext.require(), shiftId, body.result());
        return Result.success(null);
    }

    /** 门店标识只认令牌；带 storeId 参数或头一律 4001。 */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}