package com.catering.common;

import lombok.Getter;

/**
 * 推送通道的消息类型（任务书 6.3 表18）。标签只在这里定义一次，README 7.15 与前端常量都引用这里。
 *
 * <h3>方向</h3>
 * <ul>
 *   <li>{@link #AUTH}：表18 写「客户端 → 服务端」。本轮<b>扩展</b>了服务端回执（仍用 AUTH + {@code accepted} 字段，
 *       不新增类型）——I-09 的客户端封装依赖这条回执判断鉴权结果；</li>
 *   <li>{@link #HEARTBEAT}：双向。客户端每 30 秒发一次，服务端收到立即回一条（带服务端 timestamp）；</li>
 *   <li>{@link #NEW_ORDER} / {@link #ORDER_STATUS} / {@link #TABLE_STATUS} / {@link #ORDER_CANCEL}：服务端 → 客户端。</li>
 * </ul>
 */
@Getter
public enum PushMessageType {

    AUTH("鉴权"),
    NEW_ORDER("新订单"),
    ORDER_STATUS("订单状态"),
    TABLE_STATUS("桌台状态"),
    ORDER_CANCEL("订单取消"),
    HEARTBEAT("心跳");

    private final String label;

    PushMessageType(String label) {
        this.label = label;
    }

    /** 按名字反查。未知类型返回 null，由调用方决定忽略还是关闭连接。 */
    public static PushMessageType of(String name) {
        if (name == null) {
            return null;
        }
        for (PushMessageType type : values()) {
            if (type.name().equals(name)) {
                return type;
            }
        }
        return null;
    }
}
