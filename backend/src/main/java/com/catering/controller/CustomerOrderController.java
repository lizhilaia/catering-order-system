package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.CustomerOrderCreateRequest;
import com.catering.dto.CustomerOrderDetailVO;
import com.catering.dto.CustomerOrderVO;
import com.catering.dto.CustomerReviewRequest;
import com.catering.dto.CustomerReviewStatusVO;
import com.catering.dto.CustomerReviewVO;
import com.catering.service.CustomerOrderQueryService;
import com.catering.service.CustomerOrderService;
import com.catering.service.OrderReviewService;
import com.catering.security.GuestContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 顾客端下单接口（I-06，任务书 6.2 的 {@code POST /api/customer/order}）。
 * <p>
 * 门店与桌台只从访客令牌取（{@link com.catering.security.GuestContext}），请求体里没有 storeId；
 * 带 storeId 参数会被 {@code GuestScopeInterceptor} 直接 4001。
 * 权限沿用 I-05 的 scope 规则：无令牌 401、员工令牌 403，本接口未登记任何白名单。
 * <p>
 * I-07 在同一资源上新增按订单号查询，下单方法一行未改：查询逻辑在
 * {@link CustomerOrderQueryService}，不复用下单编排，避开幂等与锁那一层。
 */
@Tag(name = "顾客端-订单", description = "扫码下单与库存预扣（I-06）+ 按订单号查进度（I-07），访客令牌")
@RestController
@RequestMapping("/api/customer")
@RequiredArgsConstructor
public class CustomerOrderController {

    private final CustomerOrderService customerOrderService;
    private final CustomerOrderQueryService customerOrderQueryService;
    private final OrderReviewService orderReviewService;

    @Operation(summary = "提交订单",
            description = "服务端按库内价与规格加价重算金额；幂等键防重复提交；库存先 Redis 原子预扣、再数据库条件扣减；"
                    + "同一桌台并发提交只允许一单成功。成功后订单为待接单（status=0），桌台转已下单（status=2）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "下单成功，或同键重复提交返回原订单"),
            @ApiResponse(responseCode = "400", description = "参数校验失败 / 菜品不存在 / 幂等键被占用 / 抢锁失败（4001），"
                    + "桌台不可用或门店停业（4002），库存不足（4003）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常，含 Redis 不可用时的 fail-closed（5000）")
    })
    @PostMapping("/order")
    public Result<CustomerOrderVO> create(@Valid @RequestBody CustomerOrderCreateRequest request) {
        return Result.success(customerOrderService.create(request));
    }

    @Operation(summary = "按订单号查询",
            description = "订单号 + 令牌门店 + 令牌桌台三重校验；不一致与不存在统一 4001「订单不存在」，不泄露存在性。"
                    + "返回状态、金额、备注与下单/接单/出餐/结账四个时间（未到达为 null）及明细快照。不进缓存。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "订单不存在 / 非本桌 / 非本店 / 携带 storeId（均 4001）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/order/{orderNo}")
    public Result<CustomerOrderDetailVO> detail(@PathVariable String orderNo) {
        return Result.success(customerOrderQueryService.detail(orderNo,
                GuestContext.storeId(), GuestContext.tableId()));
    }

    @Operation(summary = "提交订单评价",
            description = "仅已结账（status=3）订单可评；评分 1-5 星，内容可选最多 500 字；一单一条，重复提交 4001。"
                    + "订单号 + 令牌门店 + 令牌桌台三重校验，不一致统一 4001「订单不存在」。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "评价成功"),
            @ApiResponse(responseCode = "400", description = "订单不存在 / 评分或内容非法 / 已评价（4001）；订单未结账（4004）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/order/{orderNo}/review")
    public Result<CustomerReviewVO> submitReview(@PathVariable String orderNo,
                                                 @Valid @RequestBody CustomerReviewRequest request) {
        return Result.success(orderReviewService.submit(orderNo,
                GuestContext.storeId(), GuestContext.tableId(), request));
    }

    @Operation(summary = "查询本单评价状态",
            description = "订单号 + 令牌门店 + 令牌桌台三重校验；未评价返回 reviewed=false。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "订单不存在（4001）"),
            @ApiResponse(responseCode = "401", description = "无令牌或令牌失效（401）"),
            @ApiResponse(responseCode = "403", description = "使用员工令牌访问（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/order/{orderNo}/review")
    public Result<CustomerReviewStatusVO> reviewStatus(@PathVariable String orderNo) {
        return Result.success(orderReviewService.status(orderNo,
                GuestContext.storeId(), GuestContext.tableId()));
    }
}
