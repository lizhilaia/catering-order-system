package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单 biz_order。表结构见 sql/schema.sql，本轮（I-06）只写创建，不做状态流转。
 * <p>
 * 金额三兄弟：total_amount 是明细合计，discount_amount 本轮恒为 0（优惠留 I-12），
 * pay_amount = total - discount。三者一律由服务端用 {@link com.catering.service.DishPricing} 重算后落库，
 * 前端传来的任何金额字段都不参与。
 * <p>
 * idempotent_key 在库上有唯一索引 uk_order_idempotent，是幂等的最终防线：服务层先查一次只是快路，
 * 真正防重复的是这条唯一索引与服务端对 DuplicateKeyException 的处理。
 */
@Data
@TableName("biz_order")
public class BizOrder {

    /** 订单来源：扫码点单。 */
    public static final int SOURCE_QR = 1;
    /** 订单来源：前台开单（I-12）。 */
    public static final int SOURCE_POS = 2;
    /** 订单状态：待接单。状态机见任务书 4.1。 */
    public static final int STATUS_PENDING = 0;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String orderNo;
    private Long storeId;
    private Long tableId;
    private String tableNo;
    private Integer source;
    private Integer status;
    private Integer guestCount;
    private BigDecimal totalAmount;
    private BigDecimal discountAmount;
    private BigDecimal payAmount;
    private String remark;
    private String idempotentKey;

    private LocalDateTime acceptedAt;
    private LocalDateTime readyAt;
    private LocalDateTime settledAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
