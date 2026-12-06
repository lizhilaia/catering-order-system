package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.CustomerCategoryVO;
import com.catering.dto.CustomerDishVO;
import com.catering.security.GuestContext;
import com.catering.service.CustomerDishService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 顾客端只读菜品接口（I-05）：分类、整店菜单、菜品详情。全部只读，唯一的写操作是入店的 guest-token。
 * <p>
 * 门店只从访客令牌取（{@link GuestContext#storeId()}），接口签名里没有 storeId 参数；
 * 请求若带 storeId，{@code GuestScopeInterceptor} 直接 4001。
 * 列表不分页，详情不缓存，越店/下架统一 4001「菜品不存在」。
 */
@Tag(name = "顾客端-菜品", description = "分类、整店菜单与菜品详情（I-05，只读，访客令牌）")
@RestController
@RequestMapping("/api/customer")
@RequiredArgsConstructor
public class CustomerDishController {

    private final CustomerDishService customerDishService;

    @Operation(summary = "分类列表", description = "只返回启用分类，按排序号升序。结果进缓存 catering:customer:cat:{storeId}。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "携带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/dish-categories")
    public Result<List<CustomerCategoryVO>> categories() {
        return Result.success(customerDishService.categories(GuestContext.storeId()));
    }

    @Operation(summary = "菜单列表",
            description = "整店上架菜品，不分页；categoryId 缺省或 0 为全部。上限 500 条，超出截断并记 warn，仍返回 200。"
                    + "结果进缓存 catering:customer:dish:{storeId}:{categoryId}。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "携带 storeId 参数（4001）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/dish/list")
    public Result<List<CustomerDishVO>> list(@RequestParam(required = false) Long categoryId) {
        return Result.success(customerDishService.dishes(GuestContext.storeId(), categoryId));
    }

    @Operation(summary = "菜品详情",
            description = "含只读规格（名称、已叠加基础价的售价、是否售罄），不含库存数值。直查库不缓存；"
                    + "越店或下架统一 4001「菜品不存在」。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "菜品不存在 / 不属于本站 / 已下架（4001），或携带 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/dish/{dishId}")
    public Result<CustomerDishVO> detail(@PathVariable Long dishId) {
        return Result.success(customerDishService.detail(GuestContext.storeId(), dishId));
    }
}