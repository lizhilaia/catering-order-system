package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单评价 order_review。一单至多一条（uk_review_order），只允许对已结账订单评价。
 */
@Data
@TableName("order_review")
public class OrderReview {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    private Long orderId;
    private String orderNo;
    private Long tableId;
    private String tableNo;
    /** 1-5 星。 */
    private Integer rating;
    private String content;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
