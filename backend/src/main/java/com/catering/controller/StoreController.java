package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.StoreSaveRequest;
import com.catering.dto.StoreStatusRequest;
import com.catering.dto.StoreVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.StoreScopeInterceptor;
import com.catering.security.UserContext;
import com.catering.service.StoreService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门店接口（I-03）。路径统一用复数 {@code /api/admin/stores}。
 * <p>
 * 列表与详情对总部、店长开放：总部看全部，店长只看本店（过滤在 SQL 层，total 为过滤后数量）。
 * 新增、修改、停用启用仅总部——{@link RequirePermission} 的 {@code store:manage} 最小角色为 MANAGER，
 * 但门店写操作在此额外要求总部，故用服务端角色判定而非仅凭权限点。
 */
@Tag(name = "门店", description = "门店列表、详情、新增、修改、停用启用（I-03）")
@RestController
@RequestMapping("/api/admin/stores")
@RequiredArgsConstructor
public class StoreController {

    private final StoreService storeService;

    @Operation(summary = "门店列表", description = "分页。总部返回全部门店；店长只返回本店一条。分页字段：pageNum、pageSize、total、list。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.STORE_VIEW_CODE)
    public Result<PageResult<StoreVO>> list(
            @RequestParam(defaultValue = "1") @Min(1) long pageNum,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) long pageSize) {
        return Result.success(storeService.page(UserContext.require(), pageNum, pageSize));
    }

    @Operation(summary = "门店详情", description = "总部可查任意门店；店长只能查本店，跨店返回 403。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "404", description = "门店不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{storeId}")
    @RequirePermission(PermissionCode.STORE_VIEW_CODE)
    public Result<StoreVO> detail(@PathVariable Long storeId) {
        StoreScopeInterceptor.assertStoreAccess(storeId);
        return Result.success(storeService.detail(storeId));
    }

    @Operation(summary = "新增门店", description = "仅总部。门店编码全局唯一，创建后不可修改。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）或编码重复（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "非总部访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.STORE_MANAGE_CODE)
    public Result<StoreVO> create(@Valid @RequestBody StoreSaveRequest request) {
        return Result.success(storeService.create(request));
    }

    @Operation(summary = "修改门店", description = "仅总部。门店编码不可修改。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "非总部访问（403）"),
            @ApiResponse(responseCode = "404", description = "门店不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{storeId}")
    @RequirePermission(PermissionCode.STORE_MANAGE_CODE)
    public Result<StoreVO> update(@PathVariable Long storeId, @Valid @RequestBody StoreSaveRequest request) {
        return Result.success(storeService.update(storeId, request));
    }

    @Operation(summary = "停用与启用门店", description = "仅总部。门店下仍有桌台时拒绝停用。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "操作成功"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）或门店下仍有桌台（4004）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "非总部访问（403）"),
            @ApiResponse(responseCode = "404", description = "门店不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PatchMapping("/{storeId}/status")
    @RequirePermission(PermissionCode.STORE_MANAGE_CODE)
    public Result<StoreVO> updateStatus(@PathVariable Long storeId,
                                        @Valid @RequestBody StoreStatusRequest request) {
        return Result.success(storeService.updateStatus(storeId, request.businessStatus()));
    }
}