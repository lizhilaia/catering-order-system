package com.catering.dto;

import com.catering.entity.SysUser;

import java.time.LocalDateTime;

/**
 * 员工账号视图（M-02）。**不含 password**，任何情况下都不得把口令哈希带出去。
 *
 * <h3>为什么把 roleName / storeName / statusLabel 一起给</h3>
 * 与 I-09 看板同口径：标签由服务端产出，前端不推断、不维护第二份映射。
 * 门店名由调用方批量查好传入，避免列表逐行查库（N+1）。
 */
public record AccountVO(
        Long id,
        String username,
        String realName,
        String phone,
        String roleCode,
        String roleName,
        Long storeId,
        String storeName,
        Integer status,
        String statusLabel,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {

    public static AccountVO of(SysUser user, String roleName, String storeName) {
        return new AccountVO(
                user.getId(),
                user.getUsername(),
                user.getRealName(),
                user.getPhone(),
                user.getRoleCode(),
                roleName,
                user.getStoreId(),
                storeName,
                user.getStatus(),
                statusLabel(user.getStatus()),
                user.getCreatedAt(),
                user.getUpdatedAt()
        );
    }

    /** sys_user.status：1 启用 0 停用（见 schema.sql 列注释）。 */
    public static String statusLabel(Integer status) {
        if (Integer.valueOf(1).equals(status)) {
            return "启用";
        }
        if (Integer.valueOf(0).equals(status)) {
            return "停用";
        }
        return "未知";
    }
}