package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.ReportSummaryVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.ReportService;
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
 * 统计报表（I-15，任务书 3.4 A-08；接口路径沿用 6.2 legacy 的 {@code /api/admin/report/summary}）。
 *
 * <h3>门店口径（与订单/菜品读接口<b>有意不同</b>）</h3>
 * 订单与菜品是「总部必须显式传 storeId，缺省 4001」（{@code DishStoreGuard}）；
 * 报表按 doc1 4.3「总部看板提供跨店汇总与单店下钻」，缺省语义就是汇总：
 * <ul>
 *   <li>总部不传 {@code storeId} → 全部门店汇总（{@code stores[]} 列全店）；</li>
 *   <li>总部传 {@code storeId} → 单店下钻；门店不存在 → 404；</li>
 *   <li>店长 → 一律令牌门店；传他店由 {@code StoreScopeInterceptor} 返回 403（本权限点<b>不</b>加入
 *       {@code skipsStoreParamCheck}）。</li>
 * </ul>
 *
 * <h3>4001 的来源（两类，都不改 GlobalExceptionHandler）</h3>
 * <ol>
 *   <li>{@code storeId=abc} → 参数绑定 {@code MethodArgumentTypeMismatchException} → 现有处理器返回 4001
 *       （拦截器的 {@code readStoreId} 对非数字是静默 null，兜不住）；</li>
 *   <li>日期格式错 → {@code MethodArgumentTypeMismatchException} 同样 4001；
 *       {@code from > to}、跨度 > 92 天、{@code sort} 非白名单 → {@link ReportService} 显式抛 4001。</li>
 * </ol>
 */
@Tag(name = "统计报表", description = "营业汇总、时段分布、菜品排行与门店下钻（I-15，report:view，只读）")
@RestController
@RequestMapping("/api/admin/report")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reportService;

    @Operation(summary = "营业汇总与图表数据",
            description = "时间窗含首尾整天，默认今日，上限 92 天；默认按时段（settled_at）与 TOP 10 菜品返回。"
                    + "总部不传 storeId 为跨店汇总，传则为单店下钻；店长只取令牌门店，传他店 403。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功（空窗口也返回 200，指标全 0）"),
            @ApiResponse(responseCode = "400", description = "storeId 非数字 / 日期格式错 / from 晚于 to / 跨度超 92 天 / sort 非法（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 report:view 权限（收银员）或跨门店（403）"),
            @ApiResponse(responseCode = "404", description = "总部下钻的门店不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping("/summary")
    @RequirePermission(PermissionCode.REPORT_VIEW_CODE)
    public Result<ReportSummaryVO> summary(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) String sort) {
        return Result.success(reportService.summary(UserContext.require(), storeId, dateFrom, dateTo, sort));
    }
}