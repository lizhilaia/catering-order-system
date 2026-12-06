package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 交班记录 shift_record（I-14 新建实体）。
 *
 * <h3>汇总口径（与 README 7.22 一致）</h3>
 * <ul>
 *   <li>{@code cashAmount} = 窗口内 {@code payment_record.status=1} 且 {@code method=3} 的金额合计；</li>
 *   <li>{@code onlineAmount} = 同窗口 {@code method ∈ {1,2,4}} 的金额合计；</li>
 *   <li>{@code refundAmount} = 窗口内 {@code refund_record.audit_status=1} 按 {@code audit_at} 归集的合计；</li>
 *   <li>{@code discountAmount} = 窗口内订单（{@code settled_at} 落窗）的优惠合计；I-14 新增列；</li>
 *   <li>{@code orderCount} = 窗口内已支付支付记录的 distinct 订单数。</li>
 * </ul>
 * 交班后会用同窗口、同口径再查一次库做核对，差异只 warn，不让交班失败。
 */
@Data
@TableName("shift_record")
public class ShiftRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String shiftNo;
    private Long storeId;
    private Long cashierId;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private BigDecimal cashAmount;
    private BigDecimal onlineAmount;
    private BigDecimal refundAmount;
    /** 本班优惠合计；I-14 新增列。 */
    private BigDecimal discountAmount;
    private Integer orderCount;
    /** 0 进行中 1 已交班，见 ShiftStatus。 */
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}