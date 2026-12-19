package com.catering.controller;

import com.catering.common.PageResult;
import com.catering.common.Result;
import com.catering.dto.AccountCreateRequest;
import com.catering.dto.AccountUpdateRequest;
import com.catering.dto.AccountVO;
import com.catering.dto.ResetPasswordRequest;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工账号管理（M-02，任务书 3.4 A-06）。权限点 {@code account:manage}（最小角色 MANAGER）。
 *
 * <h3>门店与层级口径</h3>
 * 严格分层：总部管理员只管理店长账号（可查看所选门店全部账号，收银员只读），
 * 店长只查看和管理本店收银员等员工账号，不允许越级或跨店管理。
 * 门店口径：总部必须显式传 {@code storeId}（缺省 4001，{@code storeId=0} 表示总部账号），
 * 店长忽略传入值一律取令牌门店；店长传他店由 {@link com.catering.security.StoreScopeInterceptor} 拦成 403。
 *
 * <h3>分页边界</h3>
 * 不写 {@code @Min/@Max}：项目没有类级 {@code @Validated}，{@code @RequestParam} 上的约束注解不会触发，
 * 越界会静默放行。分页边界在 {@link AccountService#page} 里手工校验成 4001。
 *
 * <h3>错误分支</h3>
 * 401 无令牌；403 无 account:manage / 跨店 / 越级 / 操作自己 / 目标为总部账号；
 * 404 账号 id 不存在；400+4001 参数与业务规则冲突（见 {@link AccountService} 类注释）。
 */
@Tag(name = "员工账号", description = "账号列表、新增、修改（含停用启用）、重置密码（M-02，account:manage，最小角色 MANAGER）")
@RestController
@RequestMapping("/api/admin/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;

    @Operation(summary = "账号列表",
            description = "总部须传 storeId（0 表示总部账号；门店则返回该店全部账号，收银员只读）；"
                    + "店长只返回本店收银员等员工账号（roleCode 仅允许 CASHIER）。"
                    + "keyword 同时匹配用户名与姓名；总部 roleCode 允许 HQ_ADMIN / MANAGER / CASHIER；status 只允许 0 / 1。"
                    + "响应不含 password，roleName / storeName / statusLabel 由服务端给出。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功"),
            @ApiResponse(responseCode = "400", description = "总部未指定 storeId、角色或状态非法、分页越界（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 account:manage、跨门店、店长查看非员工角色（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @GetMapping
    @RequirePermission(PermissionCode.ACCOUNT_MANAGE_CODE)
    public Result<PageResult<AccountVO>> list(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String roleCode,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.success(accountService.page(UserContext.require(), storeId, keyword, roleCode, status,
                pageNum, pageSize));
    }

    @Operation(summary = "新增账号",
            description = "用户名 4~32 位字母数字下划线且全局唯一；密码 8~32 位且含字母与数字，BCrypt 落库不回显；"
                    + "严格分层：总部只能创建店长（MANAGER），店长只能创建本店收银员等员工账号（CASHIER）。新账号默认启用。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "创建成功"),
            @ApiResponse(responseCode = "400", description = "用户名重复、密码不合规、角色非法或未启用、门店不合法（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "无 account:manage、跨店、越级（店长建店长、总部建收银员）或创建总部账号（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping
    @RequirePermission(PermissionCode.ACCOUNT_MANAGE_CODE)
    public Result<AccountVO> create(@RequestParam(required = false) Long storeId,
                                    @Valid @RequestBody AccountCreateRequest request) {
        return Result.success(accountService.create(UserContext.require(), storeId, request));
    }

    @Operation(summary = "修改账号",
            description = "只改 realName / phone / roleCode / status；username 与 storeId 不可改。"
                    + "停用与启用也走这里。严格分层：总部只能操作店长且角色只能保持店长；店长只能操作本店收银员等员工。"
                    + "停用最后一名启用店长会被拒（4001）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "修改成功"),
            @ApiResponse(responseCode = "400", description = "角色非法或未启用、状态非法、最后一名店长（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨店、越级（总部改收银员、店长改店长、角色越级）、操作自己、目标为总部账号（403）"),
            @ApiResponse(responseCode = "404", description = "账号不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PutMapping("/{id}")
    @RequirePermission(PermissionCode.ACCOUNT_MANAGE_CODE)
    public Result<AccountVO> update(@PathVariable Long id,
                                    @Valid @RequestBody AccountUpdateRequest request) {
        return Result.success(accountService.update(UserContext.require(), id, request));
    }

    @Operation(summary = "重置密码",
            description = "新密码 8~32 位且含字母与数字，服务端 BCrypt 落库，响应不回显。"
                    + "注意：重置不会让该账号已签发的令牌失效（JWT 无状态，12 小时）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "重置成功"),
            @ApiResponse(responseCode = "400", description = "密码不合规（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨店、越级（总部重置收银员、店长重置店长）、重置自己、目标为总部账号（403）"),
            @ApiResponse(responseCode = "404", description = "账号不存在（404）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/{id}/reset-password")
    @RequirePermission(PermissionCode.ACCOUNT_MANAGE_CODE)
    public Result<Void> resetPassword(@PathVariable Long id,
                                      @Valid @RequestBody ResetPasswordRequest request) {
        accountService.resetPassword(UserContext.require(), id, request);
        return Result.success();
    }
}