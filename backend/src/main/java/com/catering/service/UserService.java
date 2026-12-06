package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.AuthUserVO;
import com.catering.entity.Store;
import com.catering.entity.SysRole;
import com.catering.entity.SysUser;
import com.catering.mapper.StoreMapper;
import com.catering.mapper.SysRoleMapper;
import com.catering.mapper.SysUserMapper;
import com.catering.security.LoginUser;
import com.catering.security.PermissionCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 账号与角色服务。口令使用 BCrypt 校验，对外只暴露 {@link AuthUserVO}。
 * <p>
 * 角色权限取自 sys_role.permission 配置串，并按 {@link PermissionCode} 过滤——库中若残留
 * 不在清单内的权限码会被丢弃，保证 /api/auth/me 返回的 permissions 只包含清单内权限点。
 * 总部 {@code admin:*} 视为通配，保留但不展开。
 *
 * <p><b>登录失败提示文案唯一</b>（任务书 6.1）：账号不存在、密码错误、账号停用、角色未配置或已停用
 * 四种原因一律返回 {@link ErrorCode#LOGIN_FAILED} 的默认文案，真实原因只写服务端 warn 日志——
 * 不给任何可以枚举账号或探测状态的差异化反馈。M-02 起统一（此前停用账号带了独立文案）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final StoreMapper storeMapper;
    private final BCryptPasswordEncoder passwordEncoder;

    /**
     * 校验账号口令。账号不存在、密码错误、账号停用、角色未配置或已停用统一返回 4005（HTTP 400），
     * 提示文案一致，真实原因只进服务端日志，不区分原因以免枚举账号。
     */
    public LoginUser authenticate(String username, String rawPassword) {
        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username));
        if (user == null) {
            log.warn("登录失败：账号不存在 username={}", username);
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if (!passwordEncoder.matches(rawPassword, user.getPassword())) {
            log.warn("登录失败：密码不匹配 username={}", username);
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if (!Integer.valueOf(1).equals(user.getStatus())) {
            log.warn("登录失败：账号已停用 username={}", username);
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        return toLoginUser(user);
    }

    /**
     * 按用户主键重新装载登录上下文。令牌本身只信任用户主键，角色、门店、状态一律以数据库实时值为准。
     * <p>停用即时生效就是靠这里每次请求查库：账号被停用后，已签发的令牌下一次请求即 401。
     */
    public LoginUser loadByUserId(Long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "账号不存在或已停用");
        }
        return toLoginUser(user);
    }

    public AuthUserVO toVO(LoginUser loginUser) {
        return new AuthUserVO(
                loginUser.getUserId(),
                loginUser.getUsername(),
                loginUser.getRealName(),
                loginUser.getRoleCode(),
                roleNameOf(loginUser.getRoleCode()),
                loginUser.getStoreId(),
                loginUser.getStoreName(),
                loginUser.getPermissions(),
                loginUser.getExpiresAt()
        );
    }

    private LoginUser toLoginUser(SysUser user) {
        SysRole role = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getRoleCode, user.getRoleCode()));
        if (role == null || !Integer.valueOf(1).equals(role.getStatus())) {
            // 与其它登录失败共用同一文案；真实原因（角色缺失/停用）只在服务端留痕
            log.warn("登录失败：账号角色未配置或已停用 username={} roleCode={}",
                    user.getUsername(), user.getRoleCode());
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }

        LoginUser loginUser = new LoginUser();
        loginUser.setUserId(user.getId());
        loginUser.setUsername(user.getUsername());
        loginUser.setRealName(user.getRealName());
        loginUser.setRoleCode(user.getRoleCode());
        loginUser.setStoreId(user.getStoreId());
        loginUser.setStoreName(storeNameOf(user.getStoreId()));
        loginUser.setPermissions(splitPermissions(role.getPermission()));
        return loginUser;
    }

    private String roleNameOf(String roleCode) {
        SysRole role = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getRoleCode, roleCode));
        return role == null ? "" : role.getRoleName();
    }

    private String storeNameOf(Long storeId) {
        if (storeId == null || storeId == 0L) {
            return "总部";
        }
        Store store = storeMapper.selectById(storeId);
        return store == null ? "" : store.getStoreName();
    }

    /**
     * 按 {@link PermissionCode} 归一化角色配置串：去空白、去重、丢弃清单外的码，保持清单声明顺序。
     */
    private List<String> splitPermissions(String permission) {
        if (permission == null || permission.isBlank()) {
            return Collections.emptyList();
        }
        List<String> declared = Arrays.stream(permission.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        return Arrays.stream(PermissionCode.values())
                .map(PermissionCode::getCode)
                .filter(declared::contains)
                .toList();
    }
}