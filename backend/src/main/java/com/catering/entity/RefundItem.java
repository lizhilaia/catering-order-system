package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款明细 refund_item（I-14 新增表）：一条退款记录对每个被退明细落一行。
 *
 * <p>整单退款也为每个有效明细写一行，保证 {@code Σ refund_item.amount = refund_record.amount}
 * 可以逐行断言；单品退款靠本表记录「哪些明细属于这张退款单」，审核通过时按行执行
 * 「明细 status != 3 → 3」的条件更新，rows=1 才回补库存（{@code releaseStock} 无幂等）。
 */
@Data
@TableName("refund_item")
public class RefundItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long refundId;
    private Long orderItemId;
    private Long storeId;
    private BigDecimal amount;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}