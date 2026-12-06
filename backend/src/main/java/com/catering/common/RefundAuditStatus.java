package com.catering.common;

import lombok.Getter;

/**
 * 退款审核状态，与 {@code sql/schema.sql} 的 {@code refund_record.audit_status} 注释一致：
 * 0 待审核、1 已通过、2 已驳回。
 * <p>
 * 待审核期间订单状态、库存、推送都不变；只有「已通过」才执行退款与库存回补。
 * 驳回原因写 {@code refund_record.audit_remark}（I-14 新增列）并同步写 {@code operation_log}。
 */
@Getter
public enum RefundAuditStatus {

    PENDING(0, "待审核"),
    APPROVED(1, "已通过"),
    REJECTED(2, "已驳回");

    private final int code;
    private final String label;

    RefundAuditStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static RefundAuditStatus of(Integer code) {
        if (code == null) {
            return null;
        }
        for (RefundAuditStatus value : values()) {
            if (value.code == code) {
                return value;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        RefundAuditStatus status = of(code);
        return status == null ? "未知" : status.label;
    }
}