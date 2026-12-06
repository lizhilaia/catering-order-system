package com.catering.dto;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;

/**
 * 列表排序白名单。只接受下列取值，其余一律 4001——排序字段不得来自前端任意列名，
 * 更不能原样拼进 SQL 或缓存键。
 * <p>
 * 每个取值的 {@link #getCode()} 同时作为缓存键中的排序段，保证「换排序」不会读到旧页的缓存。
 */
public enum DishSort {

    SORT_ASC("sort_asc", "按排序号升序"),
    SORT_DESC("sort_desc", "按排序号降序"),
    PRICE_ASC("price_asc", "按基础价升序"),
    PRICE_DESC("price_desc", "按基础价降序"),
    NAME_ASC("name_asc", "按名称升序"),
    UPDATED_DESC("updated_desc", "按更新时间倒序");

    /** 缺省排序，对应「先分类排序号、再菜品排序号」。 */
    public static final DishSort DEFAULT = SORT_ASC;

    private final String code;
    private final String label;

    DishSort(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 解析排序参数：null 或空白取缺省值，非法值抛 4001。 */
    public static DishSort of(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT;
        }
        for (DishSort value : values()) {
            if (value.code.equals(raw.trim())) {
                return value;
            }
        }
        throw new BizException(ErrorCode.PARAM_ERROR,
                "排序参数非法：" + raw + "，可选值 " + String.join("/", codes()));
    }

    private static String[] codes() {
        DishSort[] values = values();
        String[] result = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = values[i].code;
        }
        return result;
    }
}