package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.PosCancelRequest;
import com.catering.dto.PosOrderDetailVO;
import com.catering.dto.RefundApplyRequest;
import com.catering.dto.RefundAuditRequest;
import com.catering.dto.RefundVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosOrderService;
import com.catering.service.PosRefundService;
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

import java.util.List;

/**
 * POS 退款与整单取消（I-14，任务书 P-08、4.1、4.5、7.5）。
 *
 * <h3>门店口径</h3>
 * 所有接口<b>不接受</b> {@code storeId} 参数或 {@code X-Store-Id} 头，带了就 4001；
 * 门店只从令牌取，总部 403。{@link StoreScopeInterceptor} 对 refund:apply / refund:audit
 * 跳过「先按越店 403」的分支，参数校验下沉到 controller，与 KDS / I-11 / I-12 一致。
 *
 * <h3>没有「改状态」入口</h3>
 * 退款只走 3→5（整单或最后一条单品）与明细 3，取消只走 0→4，全部条件更新；
 * 不存在任意状态改写接口。
 */
@Tag(name = "收银台退款与取消", description = "整单/单品退款、分级审核、整单取消（I-14）")
@RestController
@RequestMapping("/api/pos")
@RequiredArgsConstructor
public class PosRefundController {

    private final PosRefundService posRefundService;
    private final PosOrderService posOrderService;

    @Operation(summary = "按订单号查订单", description = "退款入口用：扫码枪输入订单号定位，只读；只在本店范围内查找。")
    @GetMapping("/order/by-no/{orderNo}")
    @RequirePermission(PermissionCode.REFUND_APPLY_CODE)
    public Result<PosOrderDetailVO> byOrderNo(@PathVariable String orderNo, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posOrderService.detailByOrderNo(UserContext.require(), orderNo));
    }

    @Operation(summary = "退款申请", description = "整单或单品；收银员超阈值（>50 元 / >30% / 跨日）落待审核，"
            + "阈值内或店长发起直接执行并回补库存。退款不改支付记录。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "申请成功（直接执行或待审核）"),
            @ApiResponse(responseCode = "400", description = "参数（4001）/ 订单状态（4004）/ 带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部 / 他店（403）"),
            @ApiResponse(responseCode = "404", description = "订单或明细不存在（404）")
    })
    @PostMapping("/order/refund")
    @RequirePermission(PermissionCode.REFUND_APPLY_CODE)
    public Result<RefundVO> apply(@Valid @RequestBody RefundApplyRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posRefundService.apply(UserContext.require(), body));
    }

    @Operation(summary = "订单退款记录", description = "该订单全部退款单与逐行金额，用于对账展示。")
    @GetMapping("/order/{orderId}/refunds")
    @RequirePermission(PermissionCode.REFUND_APPLY_CODE)
    public Result<List<RefundVO>> byOrder(@PathVariable Long orderId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posRefundService.byOrder(UserContext.require(), orderId));
    }

    @Operation(summary = "待审核退款列表", description = "店长专用：本店 audit_status=0 的退款单，按申请时间升序。")
    @GetMapping("/refund/pending")
    @RequirePermission(PermissionCode.REFUND_AUDIT_CODE)
    public Result<List<RefundVO>> pending(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posRefundService.pending(UserContext.require()));
    }

    @Operation(summary = "退款审核通过", description = "条件更新 0→1 后按 refund_item 逐条置明细 3 并回补库存；"
            + "重复审核 4004 句式。")
    @PostMapping("/refund/{refundId}/approve")
    @RequirePermission(PermissionCode.REFUND_AUDIT_CODE)
    public Result<RefundVO> approve(@PathVariable Long refundId, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posRefundService.approve(UserContext.require(), refundId));
    }

    @Operation(summary = "退款审核驳回", description = "条件更新 0→2，驳回原因写 audit_remark 与操作日志；订单与库存不变。")
    @PostMapping("/refund/{refundId}/reject")
    @RequirePermission(PermissionCode.REFUND_AUDIT_CODE)
    public Result<RefundVO> reject(@PathVariable Long refundId,
                                   @RequestBody(required = false) RefundAuditRequest body,
                                   HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posRefundService.reject(UserContext.require(), refundId, body));
    }

    @Operation(summary = "整单取消", description = "只允许 0→4；按明细回补库存；该桌无未结账订单且桌台为 2 时回退 2→1。"
            + "推送 ORDER_CANCEL（不是 ORDER_STATUS）。")
    @PostMapping("/order/cancel")
    @RequirePermission(PermissionCode.REFUND_APPLY_CODE)
    public Result<Void> cancel(@Valid @RequestBody PosCancelRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        posRefundService.cancel(UserContext.require(), body.orderId(), body.reason());
        return Result.success(null);
    }

    /** 门店标识只认令牌。带了 storeId 参数（或 X-Store-Id 头）一律 4001，与 KDS / I-11 / I-12 同句。 */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}