package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.TableSaveRequest;
import com.catering.dto.TableVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.TableService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 桌台接口（I-03）：列表、新增、修改、删除、二维码。
 * <p>
 * 店长只能维护本店桌台；总部可跨店，但须显式传 storeId。桌台状态由业务流程写入，
 * 本控制器不提供任何改状态入口。
 */
@Tag(name = "桌台", description = "桌台列表、新增、修改、删除与二维码（I-03）")
@RestController
@RequestMapping("/api/admin/tables")
@RequiredArgsConstructor
public class DiningTableController {

    private final TableService tableService;

    @Operation(summary = "桌台列表", description = "店长只返回本店桌台；总部可用 storeId 过滤。status 同时返回数值、中文名与颜色。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    public Result<PageResult<TableVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(defaultValue = "1") @Min(1) long pageNum,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) long pageSize) {
        return Result.success(tableService.page(UserContext.require(), storeId, pageNum, pageSize));
    }

    @Operation(summary = "新增桌台", description = "新建桌台状态固定为空闲（0）；桌号门店内唯一。状态不接受入参。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）或桌号重复（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.TABLE_MANAGE_CODE)
    public Result<TableVO> create(@RequestParam(required = false) Long storeId,
                                  @Valid @RequestBody TableSaveRequest request) {
        return Result.success(tableService.create(UserContext.require(), storeId, request));
    }

    @Operation(summary = "修改桌台", description = "修改桌号、区域、容纳人数；不修改状态。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "参数校验失败（4001）或桌号重复（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{tableId}")
    @RequirePermission(PermissionCode.TABLE_MANAGE_CODE)
    public Result<TableVO> update(@PathVariable Long tableId, @Valid @RequestBody TableSaveRequest request) {
        return Result.success(tableService.update(UserContext.require(), tableId, request));
    }

    @Operation(summary = "删除桌台", description = "仅空闲桌台可删除；逻辑删除。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "删除成功"),
            @ApiResponse(responseCode = "400", description = "桌台非空闲，不允许删除（4004）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @DeleteMapping("/{tableId}")
    @RequirePermission(PermissionCode.TABLE_MANAGE_CODE)
    public Result<Void> delete(@PathVariable Long tableId) {
        tableService.delete(UserContext.require(), tableId);
        return Result.success();
    }

    @Operation(summary = "桌台二维码", description = "返回 pages/menu?storeId=XX&tableId=XX&sig=XX。sig 为 I-05 换访客令牌时的校验依据；不返回密钥，也不能取到其他门店的码。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "生成成功"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "404", description = "桌台不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{tableId}/qr-code")
    @RequirePermission(PermissionCode.TABLE_MANAGE_CODE)
    public Result<String> qrcode(@PathVariable Long tableId) {
        return Result.success(tableService.qrCode(tableId));
    }
}