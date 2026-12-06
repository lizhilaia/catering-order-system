package com.catering.controller;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.dto.PosTableVO;
import com.catering.dto.TableActionRequest;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.PosTableService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * POS 桌台总览与开台 / 清台（I-11，任务书 P-01/P-02、7.3）。
 *
 * <h3>门店口径</h3>
 * 三个接口都<b>不接受</b> {@code storeId} 参数或 {@code X-Store-Id} 头：门店只从令牌取，
 * 带了就 4001（不静默忽略）。总部账号在服务层被拒（403，POS 是门店端）。
 * 与 KDS 一样，参数校验下沉到 controller，{@link StoreScopeInterceptor} 对本权限点跳过
 * 「先按越店 403」的分支，否则他店 storeId 会先变 403、契约不统一。
 *
 * <h3>没有改状态入口</h3>
 * 开台只允许 0→1、清台只允许 4→0；入参只有桌台主键，不存在 status 字段。
 * 404 桌台不存在；403 他店桌台 / 总部 / 无 table:open；4002 状态不允许。
 */
@Tag(name = "收银台桌台", description = "POS 桌台总览、开台、清台（I-11，table:open）")
@RestController
@RequestMapping("/api/pos/table")
@RequiredArgsConstructor
public class PosTableController {

    private final PosTableService posTableService;

    @Operation(summary = "桌台总览",
            description = "本店全部桌台（不分页），按区域、桌号升序；每卡带未结账订单 pay_amount 合计。"
                    + "门店只从令牌取，带 storeId 参数或 X-Store-Id 头返回 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "带 storeId 参数或头（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部账号或跨店访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/list")
    @RequirePermission(PermissionCode.TABLE_OPEN_CODE)
    public Result<List<PosTableVO>> list(HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posTableService.list(UserContext.require()));
    }

    @Operation(summary = "开台", description = "只允许 空闲(0) → 已开台(1)；持桌台行锁判定后条件更新，"
            + "影响 0 行或状态不符返回 4002 并带当前状态标签。与任务书 6.2 legacy I-07 同路径。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回更新后的桌台卡片"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）/ 状态不允许（4002）/ 带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部账号 / 他店桌台（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/open")
    @RequirePermission(PermissionCode.TABLE_OPEN_CODE)
    public Result<PosTableVO> open(@Valid @RequestBody TableActionRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posTableService.open(UserContext.require(), body.tableId()));
    }

    @Operation(summary = "清台", description = "只允许 待清台(4) → 空闲(0)，且该桌没有未结账订单"
            + "（status ∈ 0/1/2）；否则 4002。持桌台行锁判定后条件更新，不把 EXISTS 写进 UPDATE。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回更新后的桌台卡片"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）/ 状态或未结账单不允许（4002）/ 带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "总部账号 / 他店桌台（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/clear")
    @RequirePermission(PermissionCode.TABLE_OPEN_CODE)
    public Result<PosTableVO> clear(@Valid @RequestBody TableActionRequest body, HttpServletRequest request) {
        assertNoStoreId(request);
        return Result.success(posTableService.clear(UserContext.require(), body.tableId()));
    }

    /** 门店标识只认令牌。带了 storeId 参数（或 X-Store-Id 头）一律 4001，与 KDS 同句。 */
    private void assertNoStoreId(HttpServletRequest request) {
        if (request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM) != null
                || request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店由登录令牌决定，不接受 storeId 参数");
        }
    }
}