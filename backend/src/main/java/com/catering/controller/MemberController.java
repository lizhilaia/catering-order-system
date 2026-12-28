package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.MemberCreateRequest;
import com.catering.dto.MemberRechargeRequest;
import com.catering.dto.MemberStatusRequest;
import com.catering.dto.MemberTransactionVO;
import com.catering.dto.MemberVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.MemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会员管理（I-24，admin 端）。权限点 {@code member:view} / {@code member:manage}（最小角色 MANAGER），
 * 收银员不可见也不可调（与 I-22 收银菜单收口一致）。
 *
 * <h3>门店口径</h3>
 * 与员工账号列表一致：总部必须显式传 {@code storeId}（缺省 4001），店长忽略传入值一律取令牌门店；
 * 店长传他店由 {@link com.catering.security.StoreScopeInterceptor} 拦成 403；
 * 按 id 操作的接口（停用启用 / 充值 / 流水）在服务层用 {@code DishStoreGuard.assertOwned} 做归属校验。
 *
 * <h3>模拟充值</h3>
 * 只加余额与累计充值并写流水，不写 payment_record、不进交班、不进报表；项目不接任何真实支付通道。
 */
@Tag(name = "会员管理", description = "会员列表、开卡、停用启用、模拟充值、余额流水（I-24，member:view / member:manage，最小角色 MANAGER）")
@RestController
@RequestMapping("/api/admin/members")
@RequiredArgsConstructor
public class MemberController {

    private final MemberService memberService;

    @Operation(summary = "会员列表",
            description = "总部须传 storeId（缺省 4001）；店长取令牌本店。keyword 同时匹配手机号与姓名；status 只允许 0 / 1；"
                    + "分页边界在服务层校验（pageSize ≤ 100）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId、状态或分页越界（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 member:view、跨门店（403）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.MEMBER_VIEW_CODE)
    public Result<PageResult<MemberVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.success(memberService.page(UserContext.require(), storeId, keyword, status, pageNum, pageSize));
    }

    @Operation(summary = "会员开卡",
            description = "手机号 11 位 ^1[3-9]\\d{9}$、姓名 1–32；同店手机号唯一（含停用）→ 4001「该手机号已开卡」；"
                    + "开卡余额 0，不自动充值。总部须传 storeId，店长取令牌门店。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "开卡成功"),
            @ApiResponse(responseCode = "400", description = "手机号/姓名非法、手机号已开卡、总部缺 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 member:manage、跨门店（403）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.MEMBER_MANAGE_CODE)
    public Result<MemberVO> create(@RequestParam(required = false) Long storeId,
                                   @RequestBody MemberCreateRequest request) {
        return Result.success(memberService.create(UserContext.require(), storeId, request));
    }

    @Operation(summary = "停用 / 启用会员",
            description = "status：1 正常、0 停用；按 id 归属校验，越店 403、不存在 404；不提供删除接口。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "状态非法（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 member:manage、跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "会员不存在（404）")
    })
    @PatchMapping("/{id}/status")
    @RequirePermission(PermissionCode.MEMBER_MANAGE_CODE)
    public Result<MemberVO> updateStatus(@PathVariable Long id,
                                         @RequestBody MemberStatusRequest request) {
        return Result.success(memberService.updateStatus(UserContext.require(), id, request));
    }

    @Operation(summary = "模拟充值",
            description = "金额 0.01–50000.00 且最多两位小数；仅启用会员可充；只加余额与累计充值并写 RECHARGE 流水与操作日志；"
                    + "不写 payment_record、不进交班、不进报表（模拟充值，不接真实支付通道）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "充值成功，返回最新会员"),
            @ApiResponse(responseCode = "400", description = "金额非法、会员已停用（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 member:manage、跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "会员不存在（404）")
    })
    @PostMapping("/{id}/recharge")
    @RequirePermission(PermissionCode.MEMBER_MANAGE_CODE)
    public Result<MemberVO> recharge(@PathVariable Long id,
                                     @RequestBody MemberRechargeRequest request) {
        return Result.success(memberService.recharge(UserContext.require(), id, request));
    }

    @Operation(summary = "会员余额流水",
            description = "按发生时间倒序；type 可空或 1 充值 / 2 消费 / 3 退款回补；含 typeLabel、amount、balanceAfter、"
                    + "orderNo、refundNo、operatorName、createdAt。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "类型或分页越界（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 member:view、跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "会员不存在（404）")
    })
    @GetMapping("/{id}/transactions")
    @RequirePermission(PermissionCode.MEMBER_VIEW_CODE)
    public Result<PageResult<MemberTransactionVO>> transactions(@PathVariable Long id,
                                                                @RequestParam(required = false) Integer type,
                                                                @RequestParam(defaultValue = "1") long pageNum,
                                                                @RequestParam(defaultValue = "20") long pageSize) {
        return Result.success(memberService.transactions(UserContext.require(), id, type, pageNum, pageSize));
    }
}
