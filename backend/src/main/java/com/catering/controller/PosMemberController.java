package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.MemberLookupVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosMemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 收银台选会员（I-24，POS 端）。权限点 {@code order:settle}（最小角色 CASHIER），不新增第三个权限码。
 *
 * <h3>门店口径</h3>
 * 与 POS 其它接口一致：门店只从令牌取，<b>不接受</b> {@code storeId} 参数或 {@code X-Store-Id} 头，带了就 4001；
 * 总部账号 403（POS 是门店端）。只返回本店启用会员。
 */
@Tag(name = "收银台选会员", description = "POS 结算选本店启用会员（I-24，order:settle，最小角色 CASHIER）")
@RestController
@RequestMapping("/api/pos")
@RequiredArgsConstructor
public class PosMemberController {

    private final PosMemberService posMemberService;

    @Operation(summary = "会员模糊查询",
            description = "仅令牌门店启用会员，手机号或姓名匹配，最多 10 条；返回 id / name / phone / balance；"
                    + "keyword 为空返回空列表；不接受 storeId 参数或头（带即 4001）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "带 storeId 参数或头（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部账号（403）")
    })
    @GetMapping("/member/lookup")
    @RequirePermission(PermissionCode.ORDER_SETTLE_CODE)
    public Result<List<MemberLookupVO>> lookup(@RequestParam(required = false) String keyword,
                                               HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
        return Result.success(posMemberService.lookup(UserContext.require(), keyword));
    }
}
