package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.IncrementalPullVO;
import com.catering.dto.KdsOrderVO;
import com.catering.dto.KitchenTicketLogRequest;
import com.catering.dto.KitchenTicketLogVO;
import com.catering.dto.KitchenTicketVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.KdsOrderService;
import com.catering.service.KdsTicketService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后厨看板（I-09，任务书 6.2 的 KDS 三条接口；I-10 增加增量拉取）。权限点 {@code kds:view}（最小角色 MANAGER）。
 *
 * <h3>门店口径</h3>
 * 四个接口（含 I-10 的增量拉取）都<b>不接受</b> {@code storeId} 参数：门店只从令牌取，带了就 4001（不静默忽略，
 * 否则调用方会误以为参数生效）。总部账号在服务层被拒（403，理由见 {@link KdsOrderService}）。
 *
 * <h3>错误分支</h3>
 * 401 无令牌；403 无 kds:view / 总部 / 跨店 id；404 订单不存在；
 * 400+4004 状态不允许（message 带当前状态标签，data 为 null）；400+4001 路径 id 非数字、携带 storeId 参数或 since 非法。
 */
@Tag(name = "后厨看板", description = "KDS 列表、接单、出餐（I-09，kds:view，最小角色 MANAGER）")
@RestController
@RequestMapping("/api/kds/order")
@RequiredArgsConstructor
public class KdsOrderController {

    private final KdsOrderService kdsOrderService;
    private final KdsTicketService kdsTicketService;

    @Operation(summary = "看板列表",
            description = "本店待接单 + 制作中（不限创建时间）+ 已出餐（今日创建或今日出餐）；"
                    + "排序 created_at desc，最多 200 张。门店只从令牌取，带 storeId 参数返回 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "带了 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view 或总部账号（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/list")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<List<KdsOrderVO>> list(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsOrderService.activeList(UserContext.require()));
    }

    @Operation(summary = "增量拉取",
            description = "断线重连后补齐用：本店 updated_at >= (since - 10 秒回退窗口) 的订单，"
                    + "包含全部状态 0–5（终态由前端移除）；超 200 条返回 hasMore=true，由前端回退整表。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回 serverTime / hasMore / orders"),
            @ApiResponse(responseCode = "400", description = "since 缺失或非法（4001）/ 带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view 或总部账号（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/incremental")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<IncrementalPullVO> incremental(
            @RequestParam(name = "since", required = false) String since,
            HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsOrderService.incremental(UserContext.require(), since));
    }

    @Operation(summary = "接单", description = "只允许 待接单(0) → 制作中(1)；条件更新影响 0 行返回 4004 并带当前状态标签。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回更新后的卡片"),
            @ApiResponse(responseCode = "400", description = "状态不允许（4004）/ 带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view、总部账号或跨店订单（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/{id}/accept")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<KdsOrderVO> accept(@PathVariable Long id, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsOrderService.accept(UserContext.require(), id));
    }

    @Operation(summary = "出餐", description = "只允许 制作中(1) → 已出餐(2)；待接单直接出餐返回 4004（跳级被拒）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回更新后的卡片"),
            @ApiResponse(responseCode = "400", description = "状态不允许（4004）/ 带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view、总部账号或跨店订单（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/{id}/ready")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<KdsOrderVO> ready(@PathVariable Long id, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsOrderService.ready(UserContext.require(), id));
    }

    @Operation(summary = "后厨制作单内容",
            description = "只允许待接单(0) / 制作中(1) 订单；返回门店、桌号、订单号、时间、有效明细（不含已退）与整单备注；"
                    + "printCount 为已完成打印次数（不含本次），预览不计次数。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "状态不允许（4004）/ 带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view、总部账号或跨店订单（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{id}/ticket")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<KitchenTicketVO> ticket(@PathVariable Long id, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsTicketService.ticket(UserContext.require(), id));
    }

    @Operation(summary = "记录制作单打印结果",
            description = "可观测三态 PRINTED / BLOCKED / ERROR；首次记「打印制作单」，之后记「重打制作单」；"
                    + "不改变订单状态，不生成任何支付/库存记录。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回含本次的累计次数与服务端打印时间"),
            @ApiResponse(responseCode = "400", description = "结果非法或状态不允许（4001/4004）/ 带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 kds:view、总部账号或跨店订单（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/{id}/ticket/log")
    @RequirePermission(PermissionCode.KDS_VIEW_CODE)
    public Result<KitchenTicketLogVO> logTicket(@PathVariable Long id,
                                                @Valid @RequestBody KitchenTicketLogRequest body,
                                                HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(kdsTicketService.log(UserContext.require(), id, body.result()));
    }

    /**
     * 门店标识只认令牌。带了 storeId 参数（或 X-Store-Id 头）一律 4001，
     * 与顾客端「不接受 storeId 传参」的口径保持一致。
     */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}