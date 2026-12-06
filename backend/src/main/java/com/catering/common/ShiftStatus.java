package com.catering.common;

import lombok.Getter;

/**
 * 班次状态，与 {@code sql/schema.sql} 的 {@code shift_record.status} 注释一致：
 * 0 进行中、1 已交班。
 * <p>
 * 同一收银员同时只能有一个「进行中」班次：开班时锁 {@code sys_user} 行再查再插，
 * 不依赖库上唯一键（{@code shift_record} 没有该维度的唯一约束）。
 */
@Getter
public enum ShiftStatus {

    OPEN(0, "进行中"),
    CLOSED(1, "已交班");

    private final int code;
    private final String label;

    ShiftStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static ShiftStatus of(Integer code) {
        if (code == null) {
            return null;
        }
        for (ShiftStatus value : values()) {
            if (value.code == code) {
                return value;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        ShiftStatus status = of(code);
        return status == null ? "未知" : status.label;
    }
}