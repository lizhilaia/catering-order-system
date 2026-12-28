package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.PosAddItemsRequest;
import com.catering.dto.PosCheckoutRequest;
import com.catering.dto.PosMenuVO;
import com.catering.dto.PosOpenOrderRequest;
import com.catering.dto.PosOrderDetailVO;
import com.catering.dto.PosPaymentVO;
import com.catering.dto.PosQuantityRequest;
import com.catering.dto.PosRemarkRequest;
import com.catering.dto.PosSettleRequest;
import com.catering.dto.PosSettleVO;
import com.catering.dto.PosTableOrdersVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POS 开单、改单、结账与结算（I-12，任务书 P-04/P-05/P-06、7.3）。
 *
 * <h3>门店口径</h3>
 * 所有接口<b>不接受</b> {@code storeId} 参数或 {@code X-Store-Id} 头，带了就 4001；
 * 门店只从令牌取，总部账号 403（POS 是门店端）。
 * {@link StoreScopeInterceptor} 对 order:create / order:settle 跳过「先按越店 403」的分支，
 * 参数校验下沉到 controller，口径与 KDS / I-11 完全一致。
 *
 * <h3>没有「改状态」入口</h3>
 * 不存在任何手工改订单/桌台状态的接口：开单只建 0 状态订单，改单只改内容、
 * 结账只走 2→3，结算只走 2→3 并把桌台 3→4。所有状态变更都是条件更新，影响 0 行即拒绝。
 */
@Tag(name = "收银台开单与结算", description = "POS 开单、改单、退菜、结账、结算与模拟支付（I-12）")
@RestController
@RequestMapping("/api/pos")
@RequiredArgsConstructor
public class PosOrderController {

    private final PosOrderService posOrderService;

    // ------------------------------------------------------------------ 读

    @Operation(summary = "点菜菜单", description = "本店在售分类 + 菜品 + 规格；复用顾客端可见性与定价，规格批量返回。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "带 storeId 参数或头（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部账号（403）")
    })
    @GetMapping("/order/menu")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosMenuVO> menu(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.menu(UserContext.require()));
    }

    @Operation(summary = "桌台当前订单", description = "按桌台聚合未结账订单（0/1/2）与应收合计，发起结账与结算页使用。")
    @GetMapping("/order/table/{tableId}")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosTableOrdersVO> tableOrders(@PathVariable Long tableId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.tableOrders(UserContext.require(), tableId));
    }

    @Operation(summary = "订单详情", description = "含明细主键、规格与状态标签；改单与结算页使用。")
    @GetMapping("/order/{orderId}")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> detail(@PathVariable Long orderId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.detail(UserContext.require(), orderId));
    }

    @Operation(summary = "支付单状态", description = "前端轮询用；只读，不改变订单/桌台/支付状态。")
    @GetMapping("/pay/{payNo}")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<PosPaymentVO> payment(@PathVariable String payNo, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.payment(UserContext.require(), payNo));
    }

    // ------------------------------------------------------------------ 开单 / 改单

    @Operation(summary = "前台开单", description = "桌台必须 1/2；source=2、status=0；复用扫码下单的幂等、桌台锁与库存预扣。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "开单成功，返回订单详情"),
            @ApiResponse(responseCode = "400", description = "参数（4001）/ 桌台不可用（4002）/ 库存不足（4003）/ 带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部 / 他店 / 无 order:create（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）")
    })
    @PostMapping("/order/open")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> open(@Valid @RequestBody PosOpenOrderRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.open(UserContext.require(), body));
    }

    @Operation(summary = "加菜", description = "订单 0/1 可加；新明细继承订单明细状态；库存复用预扣 + 条件扣减；提交后推同状态 ORDER_STATUS。")
    @PostMapping("/order/{orderId}/items")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> addItems(@PathVariable Long orderId,
                                             @Valid @RequestBody PosAddItemsRequest body,
                                             HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.addItems(UserContext.require(), orderId, body));
    }

    @Operation(summary = "改数量", description = "传目标数量（≥1）；增加扣库存、减少回补库存；已出餐订单 4004。")
    @PatchMapping("/order/{orderId}/items/{itemId}")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> changeQuantity(@PathVariable Long orderId, @PathVariable Long itemId,
                                                   @Valid @RequestBody PosQuantityRequest body,
                                                   HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.changeQuantity(UserContext.require(), orderId, itemId, body));
    }

    @Operation(summary = "退菜", description = "明细置 3 保留快照并回补库存；不允许把订单退成空单（4001）。")
    @PostMapping("/order/{orderId}/items/{itemId}/return")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> returnItem(@PathVariable Long orderId, @PathVariable Long itemId,
                                               HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.returnItem(UserContext.require(), orderId, itemId));
    }

    @Operation(summary = "改备注", description = "订单 0/1 可改；只改内容不改状态；提交后推同状态 ORDER_STATUS。")
    @PatchMapping("/order/{orderId}")
    @RequirePermission(PermissionCode.ORDER_CREATE_CODE)
    public Result<PosOrderDetailVO> updateRemark(@PathVariable Long orderId,
                                                 @Valid @RequestBody PosRemarkRequest body,
                                                 HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.updateRemark(UserContext.require(), orderId, body));
    }

    // ------------------------------------------------------------------ 结账 / 结算

    @Operation(summary = "发起结账（兼容保留）",
            description = "桌台 2→3；前置：该桌所有未结账订单都已出餐（2）。持桌台行锁后判定。"
                    + "管理端已隐藏此按钮，点击结算时后端会在同一事务内自动补做；接口保留供联调/自动化使用。")
    @PostMapping("/order/checkout")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<PosTableOrdersVO> checkout(@Valid @RequestBody PosCheckoutRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.checkout(UserContext.require(), body));
    }

    @Operation(summary = "结算", description = "订单必须 2；桌台允许 2 已下单或 3 待结账（其他 4002）。"
            + "桌台为 2 时在同一事务内自动补做发起结账（2→3）；该桌仍有未出餐订单时 4002"
            + "「仍有 N 张订单未出餐，不允许结算」。现金/银行卡/会员储值（method=5，I-24，需 memberId）即时支付，"
            + "微信/支付宝生成待支付模拟单。金额与优惠服务端重算，discount/pay/payment.amount 同源。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "结算成功（模拟支付时为待支付单）"),
            @ApiResponse(responseCode = "400", description = "参数（4001）/ 桌台状态（4002）/ 订单状态（4004）/ "
                    + "会员储值：缺 memberId、会员不存在或已停用、余额不足（4001）"),
            @ApiResponse(responseCode = "403", description = "总部 / 他店 / 折扣超限（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）")
    })
    @PostMapping("/order/{orderId}/settle")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<PosSettleVO> settle(@PathVariable Long orderId,
                                      @Valid @RequestBody PosSettleRequest body,
                                      HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.settle(UserContext.require(), orderId, body));
    }

    @Operation(summary = "演示：触发模拟支付成功",
            description = "仅用于演示与联调，UI 必须标注「模拟」；不接任何真实支付通道。"
                    + "订单已结算时幂等返回 200，并把残留待支付单关闭。")
    @PostMapping("/pay/{payNo}/mock-success")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<PosPaymentVO> mockSuccess(@PathVariable String payNo, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.mockSuccess(UserContext.require(), payNo));
    }

    /** 门店标识只认令牌。带了 storeId 参数（或 X-Store-Id 头）一律 4001，与 KDS / I-11 同句。 */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}