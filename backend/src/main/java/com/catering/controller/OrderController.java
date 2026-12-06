package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.AdminOrderDetailVO;
import com.catering.dto.AdminOrderRowVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.AdminOrderQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * 后台订单查询与导出（I-07，任务书 3.4 的 A-07）。三个接口都只读，权限点 {@code order:view}（最小角色 CASHIER）。
 * <p>
 * 门店口径与菜品列表一致：总部必传 {@code storeId}，店长由令牌决定、传别店在
 * {@link com.catering.security.StoreScopeInterceptor} 处就吃 403，进不到业务方法。
 * <p>
 * 分页边界（默认 1/20、每页上限 100）在 {@link AdminOrderQueryService} 里显式校验成 4001，
 * 不写 {@code @Min/@Max}：项目没有 {@code ConstraintViolationException} 的处理器，
 * 注解越界会变成 HTTP 500 + 5000，与错误契约不符。
 */
@Tag(name = "订单管理", description = "订单列表、详情与 CSV 导出（I-07，order:view，只读）")
@RestController
@RequestMapping("/api/admin/orders")
@RequiredArgsConstructor
public class OrderController {

    private final AdminOrderQueryService orderQueryService;

    @Operation(summary = "订单列表",
            description = "门店 + 日期区间（按下单时间，含首尾两天）+ 状态筛选；默认每页 20、上限 100；"
                    + "排序 created_at desc, id desc。总部必传 storeId，缺失 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId / 状态非法 / dateFrom 晚于 dateTo / 每页超上限（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 order:view 权限或跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.ORDER_VIEW_CODE)
    public Result<PageResult<AdminOrderRowVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.success(orderQueryService.page(UserContext.require(), storeId, dateFrom, dateTo,
                status, pageNum, pageSize));
    }

    @Operation(summary = "订单详情", description = "含明细快照与整单/明细备注。店长访问他店订单 403，订单不存在 404。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店或无权限（403）"),
            @ApiResponse(responseCode = "404", description = "订单不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/{orderId}")
    @RequirePermission(PermissionCode.ORDER_VIEW_CODE)
    public Result<AdminOrderDetailVO> detail(@PathVariable Long orderId) {
        return Result.success(orderQueryService.detail(orderId));
    }

    @Operation(summary = "导出 CSV",
            description = "与列表同筛选、不分页。text/csv;charset=UTF-8 且带 UTF-8 BOM，附件下载；"
                    + "列为订单号、桌台、来源、金额、状态、下单时间，与页面逐列一致；上限 1 万行，超出截断并记 warn。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "返回 CSV 文件流"),
            @ApiResponse(responseCode = "400", description = "筛选参数非法（4001，JSON 错误体）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无权限或跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/export")
    @RequirePermission(PermissionCode.ORDER_VIEW_CODE)
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) Integer status) {
        byte[] body = orderQueryService.exportCsv(UserContext.require(), storeId, dateFrom, dateTo, status)
                .getBytes(StandardCharsets.UTF_8);
        String filename = AdminOrderQueryService.exportFileName(dateFrom, dateTo);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.US_ASCII)
                        .build()
                        .toString())
                .body(body);
    }
}
