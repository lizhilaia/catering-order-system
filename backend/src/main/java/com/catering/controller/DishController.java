package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.DishSaveRequest;
import com.catering.dto.DishSkuSaveRequest;
import com.catering.dto.DishSkuVO;
import com.catering.dto.DishVO;
import com.catering.dto.SkuStockRequest;
import com.catering.dto.StatusRequest;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.DishService;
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

import java.util.List;

/**
 * 菜品接口（I-04）：菜品的增删改查、上下架、排序与 SKU 子资源。
 * <p>
 * 规格不单独成页：前端在菜品编辑抽屉内维护，后端仍按子资源提供最小接口。
 * 路径中的 dishId / skuId 不带 storeId，归属校验全部下沉到 {@link DishService}——
 * 按 id 查出记录后比对 store_id 与令牌门店，越店 403。
 */
@Tag(name = "菜品", description = "菜品列表、详情、新增、修改、逻辑删除、上下架与规格子资源（I-04）")
@RestController
@RequestMapping("/api/admin/dishes")
@RequiredArgsConstructor
public class DishController {

    private final DishService dishService;

    @Operation(summary = "菜品列表",
            description = "总部须传 storeId；店长只返回本店。categoryId 为空或 0 表示全部分类，"
                    + "status 为空表示不限（后台列表）。sort 取白名单，非法值 4001。"
                    + "返回最低可售价 minPrice 与「起」标记 priceFrom、派生售罄 soldOut。"
                    + "结果进缓存 catering:dish:{storeId}:list:{categoryId}:{pageNum}:{pageSize}:{sort}。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId 或 sort 非法（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.DISH_VIEW_CODE)
    public Result<PageResult<DishVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "1") @Min(1) long pageNum,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) long pageSize) {
        return Result.success(dishService.page(UserContext.require(), storeId, categoryId,
                status, sort, pageNum, pageSize));
    }

    @Operation(summary = "菜品详情", description = "带 SKU 列表；逻辑删除的菜品返回 404 且 message 明确。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在或已删除（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{dishId}")
    @RequirePermission(PermissionCode.DISH_VIEW_CODE)
    public Result<DishVO> detail(@PathVariable Long dishId) {
        return Result.success(dishService.detail(UserContext.require(), dishId));
    }

    @Operation(summary = "新增菜品",
            description = "须带至少一条 SKU；单规格也要显式建一条「标准」加价 0。同店菜品名唯一，冲突 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "参数错误、名称重复或规格为空（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishVO> create(@RequestParam(required = false) Long storeId,
                                 @Valid @RequestBody DishSaveRequest request) {
        return Result.success(dishService.create(UserContext.require(), storeId, request));
    }

    @Operation(summary = "修改菜品",
            description = "全量保存菜品字段与 SKU；未提交的既有 SKU 逻辑删除。保存后至少保留一条规格。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "参数错误、名称重复或规格被删空（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在或已删除（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{dishId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishVO> update(@PathVariable Long dishId, @Valid @RequestBody DishSaveRequest request) {
        return Result.success(dishService.update(UserContext.require(), dishId, request));
    }

    @Operation(summary = "菜品上下架", description = "status=1 上架、0 下架；与售罄是两件事。下架菜品不进顾客端列表。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "状态值非法（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PatchMapping("/{dishId}/status")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishVO> updateStatus(@PathVariable Long dishId, @Valid @RequestBody StatusRequest request) {
        return Result.success(dishService.updateStatus(UserContext.require(), dishId, request.status()));
    }

    @Operation(summary = "删除菜品", description = "逻辑删除，同时逻辑删除其下 SKU；不物理删除。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "删除成功"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @DeleteMapping("/{dishId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<Void> delete(@PathVariable Long dishId) {
        dishService.delete(UserContext.require(), dishId);
        return Result.success();
    }

    // ---------------------------------------------------------------- SKU 子资源

    @Operation(summary = "规格列表", description = "按排序号升序；含 salePrice 与 soldOut（stock==0）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{dishId}/skus")
    @RequirePermission(PermissionCode.DISH_VIEW_CODE)
    public Result<List<DishSkuVO>> listSkus(@PathVariable Long dishId) {
        return Result.success(dishService.listSkus(UserContext.require(), dishId));
    }

    @Operation(summary = "新增规格", description = "入参不得带 id；加价不小于 0、两位小数。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "参数错误或携带 id（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/{dishId}/skus")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishSkuVO> addSku(@PathVariable Long dishId, @Valid @RequestBody DishSkuSaveRequest request) {
        return Result.success(dishService.addSku(UserContext.require(), dishId, request));
    }

    @Operation(summary = "修改规格", description = "修改名称、加价、库存与排序。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "参数错误（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品或规格不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{dishId}/skus/{skuId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishSkuVO> updateSku(@PathVariable Long dishId, @PathVariable Long skuId,
                                       @Valid @RequestBody DishSkuSaveRequest request) {
        return Result.success(dishService.updateSku(UserContext.require(), dishId, skuId, request));
    }

    @Operation(summary = "调整库存", description = "手工维护库存；置 0 后接口返回 soldOut=true。不做预扣（I-06）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "库存小于 0（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品或规格不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PatchMapping("/{dishId}/skus/{skuId}/stock")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<DishSkuVO> updateStock(@PathVariable Long dishId, @PathVariable Long skuId,
                                         @Valid @RequestBody SkuStockRequest request) {
        return Result.success(dishService.updateStock(UserContext.require(), dishId, skuId, request.stock()));
    }

    @Operation(summary = "删除规格", description = "逻辑删除；删除最后一条返回 4001（每个菜品至少一条规格）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "删除成功"),
            @ApiResponse(responseCode = "400", description = "删除最后一条规格（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "菜品或规格不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @DeleteMapping("/{dishId}/skus/{skuId}")
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<Void> deleteSku(@PathVariable Long dishId, @PathVariable Long skuId) {
        dishService.deleteSku(UserContext.require(), dishId, skuId);
        return Result.success();
    }
}