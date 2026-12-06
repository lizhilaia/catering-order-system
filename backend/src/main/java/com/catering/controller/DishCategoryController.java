package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.DishCategorySaveRequest;
import com.catering.dto.DishCategoryVO;
import com.catering.dto.StatusRequest;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.DishCategoryService;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 菜品分类接口（I-04）：本店分类的增删改查、排序、启用停用。
 * <p>
 * 总部调用须带 storeId，缺省 4001；店长只用令牌门店，传别家由拦截器 403。
 * 按 id 的写操作在服务层比对记录归属，越店 403。
 */
@Tag(name = "菜品分类", description = "分类列表、新增、修改、删除、排序与启停（I-04）")
@RestController
@RequestMapping("/api/admin/dish-categories")
@RequiredArgsConstructor
public class DishCategoryController {

    private final DishCategoryService categoryService;

    @Operation(summary = "分类列表",
            description = "每页上限 100（菜品编辑抽屉的分类下拉直接复用本接口，不另建 /options）。"
                    + "总部须传 storeId；店长只返回本店。结果进缓存 catering:dish:{storeId}:cat。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店访问被拒绝（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.DISH_VIEW_CODE)
    public Result<PageResult<DishCategoryVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(defaultValue = "1") @Min(1) long pageNum,
            @RequestParam(defaultValue = "100") @Min(1) @Max(100) long pageSize) {
        return Result.success(categoryService.page(UserContext.require(), storeId, pageNum, pageSize));
    }

    @Operation(summary = "新增分类", description = "同店分类名唯一，冲突返回 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "参数错误或分类名重复（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishCategoryVO> create(@RequestParam(required = false) Long storeId,
                                         @Valid @RequestBody DishCategorySaveRequest request) {
        return Result.success(categoryService.create(UserContext.require(), storeId, request));
    }

    @Operation(summary = "修改分类", description = "修改名称与排序号；不修改启用状态。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "参数错误或分类名重复（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "分类不存在或已删除（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{categoryId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishCategoryVO> update(@PathVariable Long categoryId,
                                         @Valid @RequestBody DishCategorySaveRequest request) {
        return Result.success(categoryService.update(UserContext.require(), categoryId, request));
    }

    @Operation(summary = "分类启停", description = "status=0 停用时，分类下仍有未删除菜品则 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "分类下仍有菜品（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "分类不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PatchMapping("/{categoryId}/status")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishCategoryVO> updateStatus(@PathVariable Long categoryId,
                                               @Valid @RequestBody StatusRequest request) {
        return Result.success(categoryService.updateStatus(UserContext.require(), categoryId, request.status()));
    }

    @Operation(summary = "删除分类", description = "逻辑删除；分类下仍有未删除菜品时返回 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "删除成功"),
            @ApiResponse(responseCode = "400", description = "分类下仍有菜品（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "分类不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @DeleteMapping("/{categoryId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<Void> delete(@PathVariable Long categoryId) {
        categoryService.delete(UserContext.require(), categoryId);
        return Result.success();
    }
}