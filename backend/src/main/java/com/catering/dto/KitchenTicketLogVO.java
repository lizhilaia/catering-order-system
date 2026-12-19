package com.catering.dto;

/** 后厨制作单打印日志结果：printCount 含本次，printedAt 由服务端格式化。 */
public record KitchenTicketLogVO(
        int printCount,
        String action,
        String printedAt
) {
}
