package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.AdminReviewRowVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.OrderReviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 后台评价查看（只读）。门店口径与订单列表一致：总部传 storeId、店长只取本店；
 * 权限点 {@code review:view}（最小角色 MANAGER）：评价管理由各门店店长负责，收银员不可见。
 * 前台菜单对 HQ_ADMIN 隐藏（hiddenForRoles），总部后台不展示“评价管理”入口。
 */
@Tag(name = "评价管理", description = "后台查看顾客订单评价（review:view，最小角色 MANAGER，只读）")
@RestController
@RequestMapping("/api/admin/reviews")
@RequiredArgsConstructor
public class OrderReviewController {

    private final OrderReviewService orderReviewService;

    @Operation(summary = "评价列表",
            description = "门店 + 日期区间（按评价时间，含首尾两天）+ 评分筛选；默认每页 20、上限 100；"
                    + "排序 created_at desc, id desc。总部必传 storeId，缺失 4001。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId / 评分非法 / dateFrom 晚于 dateTo / 分页越界（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 review:view 权限（收银员）或跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.REVIEW_VIEW_CODE)
    public Result<PageResult<AdminReviewRowVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) Integer rating,
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.success(orderReviewService.page(UserContext.require(), storeId, dateFrom, dateTo,
                rating, pageNum, pageSize));
    }
}
