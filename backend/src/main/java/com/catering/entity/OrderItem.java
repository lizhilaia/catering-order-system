package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单明细 order_item。菜品名、规格名、成交单价全部是<b>下单时刻的快照</b>：
 * 菜品事后改名、改价、下架、删规格，都不能改写历史订单。
 * <p>
 * sku_id = 0 表示该菜品无规格（无规格菜品按基础价成交，跳过库存预扣与条件扣减）。
 */
@Data
@TableName("order_item")
public class OrderItem {

    /** 明细状态：待制作。 */
    public static final int STATUS_PENDING = 0;
    /** 明细状态：制作中（I-12 加菜到制作中的订单时继承）。 */
    public static final int STATUS_COOKING = 1;
    /** 明细状态：已出餐。 */
    public static final int STATUS_READY = 2;
    /** 明细状态：已退（I-12 退菜置此值，保留明细用于对账）。 */
    public static final int STATUS_REFUNDED = 3;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    private Long orderId;
    private String orderNo;
    private Long dishId;
    private String dishName;
    private Long skuId;
    private String skuName;
    private BigDecimal price;
    private Integer quantity;
    private BigDecimal amount;
    private String remark;
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
