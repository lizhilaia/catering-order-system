package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.PageResult;
import com.catering.dto.AccountCreateRequest;
import com.catering.dto.AccountUpdateRequest;
import com.catering.dto.AccountVO;
import com.catering.dto.ResetPasswordRequest;
import com.catering.entity.Store;
import com.catering.entity.SysRole;
import com.catering.entity.SysUser;
import com.catering.mapper.StoreMapper;
import com.catering.mapper.SysRoleMapper;
import com.catering.mapper.SysUserMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 员工账号管理（M-02，任务书 3.4 A-06）。
 *
 * <h3>角色 / 门店矩阵（唯一实现点，Controller 不做第二份判断）</h3>
 * <table border="1">
 *   <tr><th>操作者</th><th>可见范围</th><th>可管理对象</th><th>禁止</th></tr>
 *   <tr><td>CASHIER</td><td colspan="3">无 {@code account:manage} → 403（由 {@code @RequirePermission} 拦下）</td></tr>
 *   <tr><td>MANAGER</td><td>令牌门店（传他店由拦截器 403）；列表仅返回本店员工账号（不含店长/总部）</td>
 *       <td>本店收银员等员工账号（当前角色体系即 CASHIER）</td>
 *       <td>查看/管理 MANAGER、HQ_ADMIN、他店、操作自己</td></tr>
 *   <tr><td>HQ_ADMIN</td><td>必须显式传 storeId（0 = 总部账号；门店 = 该店全部账号，收银员只读）</td>
 *       <td>任意门店的 MANAGER（新增/编辑/停用启用/重置）</td>
 *       <td>新增或操作 CASHIER、创建 HQ_ADMIN、改/停已有 HQ_ADMIN（含自己）、操作自己</td></tr>
 * </table>
 *
 * <h3>严格分层（2026-12-18）</h3>
 * 总部管理员只管理店长账号，店长只管理本店收银员等员工账号；不允许越级或跨级管理。
 * 角色分配同样受限：总部只能分配 MANAGER，店长只能分配 CASHIER。
 * 「其他员工账号」当前角色体系仅 CASHIER；后续新增低于 MANAGER 的员工岗位角色时，
 * 在 {@link #STAFF_ROLES} 中纳入即可自动归店长管理。
 *
 * <h3>错误码口径（与交接卡一致，测试逐条断言 code）</h3>
 * <ul>
 *   <li>403：跨店、越级（总部管收银员、店长查看/管店长、总部分配收银员、店长分配店长）、
 *       操作自己（停用 / 改角色 / 重置密码）、HQ_ADMIN 目标。</li>
 *   <li>4001：用户名重复、密码不合规、角色不在清单内、角色未配置或停用、状态值非法、
 *       分页越界、总部缺 storeId、门店不存在、最后一名启用店长不可停用。</li>
 *   <li>404：账号 id 不存在。</li>
 * </ul>
 *
 * <h3>最后一名店长：先锁后判（{@code SELECT ... FOR UPDATE} 当前读）</h3>
 * 停用店长时，先用 {@code SELECT ... FOR UPDATE} 按
 * 「本店 + {@code role_code = MANAGER} + {@code status = 1}（MyBatis-Plus 再追加 {@code deleted = 0}）」
 * 把启用店长<b>加锁读出</b>，再判「是否还有别人」，最后执行普通 UPDATE；
 * 锁保持到事务提交（{@code @Transactional}）。
 *
 * <p><b>实际锁范围比查询条件宽</b>：{@code idx_user_store} 只有 {@code (store_id, deleted)}，
 * InnoDB 锁住的是本店 {@code deleted = 0} 的<b>全部账号行</b>，不只是启用店长——
 * 同店并发的账号修改 / 重置密码会短暂排队。缩小锁范围要给 {@code role_code} / {@code status} 加索引
 * （需改 {@code sql/schema.sql}），本轮不动。
 *
 * <p><b>为什么不能把 EXISTS 写在 UPDATE 里当权威</b>：M1 的双连接实测显示，InnoDB 会把 DML 子查询
 * 当作隐式锁定读——确实挡住了「两条都生效」，但代价是第二条合法请求阻塞到
 * {@code innodb_lock_wait_timeout}（默认 50s）或进死锁，且该行为依赖执行计划与隔离级别，不是可依赖的契约。
 * 显式加锁后，第二条请求在锁释放时以当前读看到最新状态，直接 4001 拒绝，不再有长阻塞。
 *
 * <h3>口令</h3>
 * 只在入参里出现，BCrypt 编码后落库；不进响应（{@link AccountVO} 无该字段）、
 * 不进 operation_log.detail、不写日志。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountService {

    private static final String ROLE_HQ = LoginUser.ROLE_HQ_ADMIN;
    private static final String ROLE_MANAGER = LoginUser.ROLE_MANAGER;
    private static final String ROLE_CASHIER = LoginUser.ROLE_CASHIER;

    /** 列表筛选允许的角色：含 HQ_ADMIN，否则总部看不到自己这一类账号。 */
    private static final Set<String> FILTER_ROLES = Set.of(ROLE_HQ, ROLE_MANAGER, ROLE_CASHIER);

    /** 可被创建 / 修改成的角色：总部账号不允许通过本接口产生或变更。 */
    private static final Set<String> ASSIGNABLE_ROLES = Set.of(ROLE_MANAGER, ROLE_CASHIER);

    /** 总部可管理的角色：严格分层，总部只管理店长账号。 */
    private static final Set<String> HQ_MANAGED_ROLES = Set.of(ROLE_MANAGER);

    /** 店长可查看/管理的本店员工角色（低于店长；当前仅 CASHIER，后续新增员工岗位角色在此扩展）。 */
    private static final Set<String> STAFF_ROLES = Set.of(ROLE_CASHIER);

    private static final Set<Integer> STATUS_VALUES = Set.of(0, 1);
    private static final int MAX_PAGE_SIZE = 100;

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final StoreMapper storeMapper;
    private final OperationLogService operationLogService;
    private final DishStoreGuard storeGuard;
    private final BCryptPasswordEncoder passwordEncoder;

    // ------------------------------------------------------------------ 列表

    public PageResult<AccountVO> page(LoginUser operator, Long storeId, String keyword, String roleCode,
                                      Integer status, long pageNum, long pageSize) {
        assertPage(pageNum, pageSize);
        assertStatusValue(status);
        String role = trimToNull(roleCode);
        if (role != null && !FILTER_ROLES.contains(role)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "角色筛选值非法，允许 HQ_ADMIN / MANAGER / CASHIER");
        }
        // 门店口径：总部必须显式传（缺 4001；storeId=0 表示总部账号），店长一律取令牌门店。
        // 店长若传了他店，StoreScopeInterceptor 已在进入本方法前拦成 403。
        Long target = storeGuard.resolveReadStore(operator, storeId);

        // 严格分层：店长列表只返回本店员工账号（当前 CASHIER），不展示店长/总部账号；
        // 总部可查看所选门店全部账号（收银员只读，操作入口由前端按可管理性隐藏，服务端写接口再拦）。
        if (!operator.isHq()) {
            if (role != null && !STAFF_ROLES.contains(role)) {
                throw new BizException(ErrorCode.FORBIDDEN, "店长只能查看本店收银员等员工账号");
            }
        }

        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getStoreId, target)
                .eq(role != null, SysUser::getRoleCode, role)
                .eq(status != null, SysUser::getStatus, status)
                .in(!operator.isHq(), SysUser::getRoleCode, STAFF_ROLES);
        String kw = trimToNull(keyword);
        if (kw != null) {
            wrapper.and(w -> w.like(SysUser::getUsername, kw).or().like(SysUser::getRealName, kw));
        }
        wrapper.orderByDesc(SysUser::getCreatedAt).orderByDesc(SysUser::getId);

        Page<SysUser> result = userMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(toVOs(result.getRecords()), result.getTotal(), pageNum, pageSize);
    }

    // ------------------------------------------------------------------ 新增

    @Transactional
    public AccountVO create(LoginUser operator, Long storeId, AccountCreateRequest request) {
        String roleCode = request.roleCode().trim();
        assertRoleAssignable(operator, roleCode);
        assertRoleEnabled(roleCode);

        String username = request.username().trim();
        assertUsernameUnique(username);

        Long target = storeGuard.resolveWriteStore(operator, storeId);
        assertStoreUsable(target);

        SysUser entity = new SysUser();
        entity.setUsername(username);
        entity.setPassword(passwordEncoder.encode(request.password()));
        entity.setRealName(request.realName().trim());
        entity.setPhone(request.phone() == null ? "" : request.phone().trim());
        entity.setRoleCode(roleCode);
        entity.setStoreId(target);
        entity.setStatus(1);
        entity.setDeleted(0);
        try {
            userMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            // 唯一键是全局的（含已逻辑删除的行），先查后插之间仍可能被并发占到
            throw new BizException(ErrorCode.PARAM_ERROR, "用户名已存在：" + username);
        }

        operationLogService.record(operator, "新增账号", OperationLogService.OBJECT_USER, entity.getId(),
                "账号 " + username + "（" + roleCode + "，门店 " + target + "）");
        return toVO(userMapper.selectById(entity.getId()));
    }

    // ------------------------------------------------------------------ 修改（含停用 / 启用）

    @Transactional
    public AccountVO update(LoginUser operator, Long id, AccountUpdateRequest request) {
        SysUser target = requireAccount(id);
        assertStatusValue(request.status());

        storeGuard.assertOwned(operator, target.getStoreId());

        String newRole = request.roleCode().trim();
        boolean disabling = Integer.valueOf(0).equals(request.status());
        boolean changingRole = !newRole.equals(target.getRoleCode());

        // 「操作自己」先判，再判目标账号角色：否则店长停用自己会先撞上「店长只能管理收银员账号」，
        // 提示文案会误导成“权限不够”而不是“不能停用自己”。
        if (target.getId().equals(operator.getUserId())) {
            if (changingRole) {
                throw new BizException(ErrorCode.FORBIDDEN, "不能修改自己的角色");
            }
            if (disabling) {
                throw new BizException(ErrorCode.FORBIDDEN, "不能停用自己的账号");
            }
        }

        assertTargetManageable(operator, target);
        assertRoleAssignable(operator, newRole);
        assertRoleEnabled(newRole);

        String realName = request.realName().trim();
        String phone = request.phone() == null ? "" : request.phone().trim();

        // 「本店是否还有别的启用店长」只在真的让这名店长离开启用状态时才需要判断：
        // 已经是停用状态的店长改名不该被这条规则拦住。
        boolean leavingActiveManager = ROLE_MANAGER.equals(target.getRoleCode())
                && Integer.valueOf(1).equals(target.getStatus())
                && (disabling || !ROLE_MANAGER.equals(newRole));

        if (leavingActiveManager) {
            // 先锁后判：查询条件是「本店 + MANAGER + status=1（MP 再追加 deleted=0）」，FOR UPDATE 是当前读 + 行锁；
            // 但 idx_user_store 只有 (store_id, deleted)，实际锁住的是本店 deleted=0 的全部账号行（不止启用店长），
            // 同店并发的账号修改 / 重置密码会短暂排队；事务里只有一条 UPDATE，排队很短。锁保持到提交。
            // 不开锁就只能信「UPDATE 里的 EXISTS 子查询」——它依赖 InnoDB 的隐式锁定读，
            // 并发时会把第二条合法请求卡到 innodb_lock_wait_timeout（M1 双连接实测：50.6s 后锁等待超时）。
            List<SysUser> activeManagers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getStoreId, target.getStoreId())
                    .eq(SysUser::getRoleCode, ROLE_MANAGER)
                    .eq(SysUser::getStatus, 1)
                    .last("FOR UPDATE"));
            boolean hasOther = activeManagers.stream().anyMatch(user -> !user.getId().equals(id));
            if (!hasOther) {
                throw new BizException(ErrorCode.PARAM_ERROR,
                        "该门店至少需要保留一名启用中的店长，不能停用或降级最后一名店长");
            }
        }
        // 判定通过后才是普通 UPDATE：不再把 EXISTS 塞进 UPDATE 当权威——它依赖 InnoDB 的隐式锁定读（当前读），
        // 不是可依赖的契约，并发时会把第二条合法请求卡到 innodb_lock_wait_timeout。
        userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, id)
                .set(SysUser::getRealName, realName)
                .set(SysUser::getPhone, phone)
                .set(SysUser::getRoleCode, newRole)
                .set(SysUser::getStatus, request.status()));

        operationLogService.record(operator, actionOf(target, request.status()),
                OperationLogService.OBJECT_USER, id,
                "账号 " + target.getUsername() + "（角色 " + target.getRoleCode() + "→" + newRole
                        + "，状态 " + target.getStatus() + "→" + request.status() + "）");
        return toVO(userMapper.selectById(id));
    }

    // ------------------------------------------------------------------ 重置密码

    @Transactional
    public void resetPassword(LoginUser operator, Long id, ResetPasswordRequest request) {
        SysUser target = requireAccount(id);
        storeGuard.assertOwned(operator, target.getStoreId());
        if (target.getId().equals(operator.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "不能重置自己的密码，请联系其他管理员操作");
        }
        assertTargetManageable(operator, target);

        userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, id)
                .set(SysUser::getPassword, passwordEncoder.encode(request.newPassword())));

        // detail 只写目标账号，明文与哈希都不进日志
        operationLogService.record(operator, "重置密码", OperationLogService.OBJECT_USER, id,
                "账号 " + target.getUsername());
    }

    // ------------------------------------------------------------------ 规则

    private SysUser requireAccount(Long id) {
        SysUser user = id == null ? null : userMapper.selectById(id);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "账号不存在");
        }
        return user;
    }

    /** 目标账号本身是否可被当前操作者管理（与「要改成什么角色」无关）。 */
    private void assertTargetManageable(LoginUser operator, SysUser target) {
        if (ROLE_HQ.equals(target.getRoleCode())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权修改总部账号");
        }
        if (operator.isHq()) {
            // 严格分层：总部只管理店长账号；收银员等员工账号由对应门店店长管理。
            if (!HQ_MANAGED_ROLES.contains(target.getRoleCode())) {
                throw new BizException(ErrorCode.FORBIDDEN, "总部只能管理店长账号，收银员等员工账号由门店店长管理");
            }
            return;
        }
        if (!STAFF_ROLES.contains(target.getRoleCode())) {
            throw new BizException(ErrorCode.FORBIDDEN, "店长只能管理本店收银员等员工账号");
        }
    }

    /** 目标角色是否允许被创建或调整为该值：总部只能 MANAGER，店长只能 STAFF_ROLES（当前 CASHIER）。 */
    private void assertRoleAssignable(LoginUser operator, String roleCode) {
        if (!ASSIGNABLE_ROLES.contains(roleCode)) {
            if (ROLE_HQ.equals(roleCode)) {
                throw new BizException(ErrorCode.FORBIDDEN, "无权创建或修改总部账号");
            }
            throw new BizException(ErrorCode.PARAM_ERROR, "角色不合法，仅允许 MANAGER / CASHIER");
        }
        if (operator.isHq()) {
            if (!HQ_MANAGED_ROLES.contains(roleCode)) {
                throw new BizException(ErrorCode.FORBIDDEN, "总部只能创建或调整为店长账号，收银员等员工账号由门店店长管理");
            }
            return;
        }
        if (!STAFF_ROLES.contains(roleCode)) {
            throw new BizException(ErrorCode.FORBIDDEN, "店长只能创建或调整为收银员等员工账号");
        }
    }

    /** sys_role 必须存在且启用，否则这个角色连登录都过不了（UserService.toLoginUser 会拒）。 */
    private void assertRoleEnabled(String roleCode) {
        SysRole role = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getRoleCode, roleCode));
        if (role == null || !Integer.valueOf(1).equals(role.getStatus())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "角色未配置或已停用：" + roleCode);
        }
    }

    /** 账号必须归属到具体门店：总部账号不允许通过本接口创建，所以 storeId=0 一律拒绝。 */
    private void assertStoreUsable(Long storeId) {
        if (storeId == null || storeId <= 0L) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店不合法，账号须归属到具体门店");
        }
        Store store = storeMapper.selectById(storeId);
        if (store == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店不存在：" + storeId);
        }
    }

    private void assertUsernameUnique(String username) {
        Long count = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username));
        if (count != null && count > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "用户名已存在：" + username);
        }
    }

    private void assertPage(long pageNum, long pageSize) {
        if (pageNum < 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "页码至少为 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每页条数允许 1–100");
        }
    }

    private void assertStatusValue(Integer status) {
        if (status != null && !STATUS_VALUES.contains(status)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "状态只能是 0（停用）或 1（启用）");
        }
    }

    private static String actionOf(SysUser before, Integer newStatus) {
        if (Integer.valueOf(1).equals(before.getStatus()) && Integer.valueOf(0).equals(newStatus)) {
            return "停用账号";
        }
        if (Integer.valueOf(0).equals(before.getStatus()) && Integer.valueOf(1).equals(newStatus)) {
            return "启用账号";
        }
        return "修改账号";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    // ------------------------------------------------------------------ 视图组装

    private AccountVO toVO(SysUser user) {
        return toVOs(List.of(user)).get(0);
    }

    /** 角色名与门店名批量查，避免列表逐行查库。 */
    private List<AccountVO> toVOs(List<SysUser> users) {
        if (users.isEmpty()) {
            return List.of();
        }
        Map<String, String> roleNames = roleMapper.selectList(null).stream()
                .collect(Collectors.toMap(SysRole::getRoleCode, SysRole::getRoleName, (a, b) -> a));
        Set<Long> storeIds = users.stream()
                .map(SysUser::getStoreId)
                .filter(Objects::nonNull)
                .filter(id -> id > 0L)
                .collect(Collectors.toSet());
        Map<Long, String> storeNames = storeIds.isEmpty()
                ? Map.of()
                : storeMapper.selectBatchIds(storeIds).stream()
                .collect(Collectors.toMap(Store::getId, Store::getStoreName, (a, b) -> a));

        return users.stream()
                .map(user -> AccountVO.of(user,
                        roleNames.getOrDefault(user.getRoleCode(), ""),
                        storeNameOf(user.getStoreId(), storeNames)))
                .toList();
    }

    private static String storeNameOf(Long storeId, Map<Long, String> storeNames) {
        if (storeId == null || storeId == 0L) {
            return "总部";
        }
        return storeNames.getOrDefault(storeId, "");
    }
}