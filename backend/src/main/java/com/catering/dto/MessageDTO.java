package com.catering.dto;

import com.catering.common.OrderStatus;
import com.catering.common.PushMessageType;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderItem;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 推送通道的统一消息体（任务书 6.3 表18）。
 *
 * <h3>四个必带字段</h3>
 * {@code type}、{@code storeId}、{@code bizId}、{@code timestamp}（epoch 毫秒）任何一条消息都带；
 * 其余字段按类型附加，{@link JsonInclude.Include#NON_NULL} 让没赋值的字段不出现在 JSON 里。
 *
 * <h3>bizId 的含义（README 7.15 同步登记）</h3>
 * AUTH = 用户主键（userId）、NEW_ORDER / ORDER_STATUS / ORDER_CANCEL = 订单号、
 * TABLE_STATUS = 桌台主键、HEARTBEAT = 会话 id。
 *
 * <h3>storeId 的权威来源</h3>
 * 服务端发出的消息一律由分组填入门店，<b>不接受消息里的 storeId 覆盖分组</b>；
 * 客户端 AUTH 里带的 storeId 只用于与账号记录做一致性校验。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class MessageDTO {

    /** 未通过校验的连接没有可信门店，拒绝回执与心跳回执在门店不可信时统一填 0。 */
    public static final long UNVERIFIED_STORE_ID = 0L;

    private PushMessageType type;
    private Long storeId;
    private String bizId;
    private long timestamp;

    // ---- AUTH：token 只许进不许出，任何回执与日志都不带它 ----
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;
    private Boolean accepted;
    /** AUTH 的失败原因；ORDER_CANCEL 复用同一字段承载取消原因。 */
    private String reason;

    // ---- NEW_ORDER ----
    private String orderNo;
    private String tableNo;
    private List<Item> items;
    private LocalDateTime createdAt;

    // ---- ORDER_STATUS ----
    private Integer oldStatus;
    private String oldStatusLabel;
    private Integer newStatus;
    private String newStatusLabel;

    // ---- TABLE_STATUS ----
    private Long tableId;
    private Integer status;
    private String statusLabel;

    /** NEW_ORDER 的菜品清单：一行明细一条，字段名与后台明细表一致。 */
    public record Item(String dishName, String skuName, Integer quantity, BigDecimal amount) {
    }

    private static MessageDTO base(PushMessageType type, Long storeId, String bizId) {
        MessageDTO dto = new MessageDTO();
        dto.setType(type);
        dto.setStoreId(storeId);
        dto.setBizId(bizId);
        dto.setTimestamp(System.currentTimeMillis());
        return dto;
    }

    /** AUTH 成功回执：门店取账号记录，bizId 取用户主键。 */
    public static MessageDTO authAccepted(Long storeId, Long userId) {
        MessageDTO dto = base(PushMessageType.AUTH, storeId, String.valueOf(userId));
        dto.setAccepted(Boolean.TRUE);
        return dto;
    }

    /** AUTH 失败回执：此时门店尚未校验通过，固定填 0，不回显客户端传的值。 */
    public static MessageDTO authRejected(String reason) {
        MessageDTO dto = base(PushMessageType.AUTH, UNVERIFIED_STORE_ID, "0");
        dto.setAccepted(Boolean.FALSE);
        dto.setReason(reason);
        return dto;
    }

    /** 心跳回执：timestamp 是服务端时间，客户端可用它发现「连着但收不到」的情况。 */
    public static MessageDTO heartbeat(Long storeId, String sessionId) {
        return base(PushMessageType.HEARTBEAT, storeId, sessionId);
    }

    public static MessageDTO newOrder(Long storeId, BizOrder order, List<OrderItem> items) {
        MessageDTO dto = base(PushMessageType.NEW_ORDER, storeId, order.getOrderNo());
        dto.setOrderNo(order.getOrderNo());
        dto.setTableNo(order.getTableNo());
        dto.setCreatedAt(order.getCreatedAt());
        dto.setItems(items.stream()
                .map(item -> new Item(item.getDishName(), item.getSkuName(), item.getQuantity(), item.getAmount()))
                .toList());
        return dto;
    }

    public static MessageDTO orderStatus(Long storeId, String orderNo, Integer oldStatus, Integer newStatus) {
        MessageDTO dto = base(PushMessageType.ORDER_STATUS, storeId, orderNo);
        dto.setOrderNo(orderNo);
        dto.setOldStatus(oldStatus);
        dto.setOldStatusLabel(OrderStatus.labelOf(oldStatus));
        dto.setNewStatus(newStatus);
        dto.setNewStatusLabel(OrderStatus.labelOf(newStatus));
        return dto;
    }

    public static MessageDTO tableStatus(Long storeId, Long tableId, Integer status, String statusLabel) {
        MessageDTO dto = base(PushMessageType.TABLE_STATUS, storeId, String.valueOf(tableId));
        dto.setTableId(tableId);
        dto.setStatus(status);
        dto.setStatusLabel(statusLabel);
        return dto;
    }

    public static MessageDTO orderCancel(Long storeId, String orderNo, String reason) {
        MessageDTO dto = base(PushMessageType.ORDER_CANCEL, storeId, orderNo);
        dto.setOrderNo(orderNo);
        dto.setReason(reason);
        return dto;
    }
}
