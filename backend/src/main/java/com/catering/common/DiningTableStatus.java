package com.catering.common;

import lombok.Getter;

/**
 * 桌台状态，与 schema.sql 的 dining_table.status 注释、任务书 4.2 表12、前端 tableStatus.ts 四处一致：
 * 0 空闲/绿、1 已开台/蓝、2 已下单/黄、3 待结账/红、4 待清台/灰。
 * <p>
 * 状态按「谁产生谁写」维护，不由任何一端反向推导：
 * 1 ← I-11 开台；2 ← I-06 下单（未开台桌也直接置 2、不经过 1，差异见 README 7.19.6）；
 * 3、4 ← I-12 结账；0 ← I-11 清台。I-03 只写 0（新建桌台），并且不碰状态字段。
 */
@Getter
public enum DiningTableStatus {

    IDLE(0, "空闲", "green"),
    OPENED(1, "已开台", "blue"),
    ORDERED(2, "已下单", "yellow"),
    PENDING_PAYMENT(3, "待结账", "red"),
    PENDING_CLEAN(4, "待清台", "gray");

    private final int code;
    private final String label;
    private final String color;

    DiningTableStatus(int code, String label, String color) {
        this.code = code;
        this.label = label;
        this.color = color;
    }

    /** 值是否落在定义范围内，用于校验入参与库内数据。 */
    public static boolean isValid(Integer code) {
        if (code == null) {
            return false;
        }
        for (DiningTableStatus value : values()) {
            if (value.code == code) {
                return true;
            }
        }
        return false;
    }
}