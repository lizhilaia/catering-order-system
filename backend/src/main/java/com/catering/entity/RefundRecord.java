package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款记录 refund_record（I-14 新建实体）。
 *
 * <h3>与支付、明细的关系</h3>
 * <ul>
 *   <li>{@code paymentId} 指向该订单 {@code payment_record.status=1} 的那条支付记录；退款<b>不写也不改</b>支付记录；</li>
 *   <li>退款金额 {@code amount} 与 {@code refund_item.amount} 的合计必须相等（服务端同一次分摊写入）；</li>
 *   <li>审核状态见 {@link com.catering.common.RefundAuditStatus}：只有「已通过」才执行库存回补；
 *       驳回原因写 {@code auditRemark}（I-14 新增列），同时写操作日志。</li>
 * </ul>
 *
 * <h3>互斥</h3>
 * 同一订单同时只允许一条 {@code audit_status=0} 的退款单（整单/单品共用，服务层校验）；
 * {@code uk_refund_item(refund_id, order_item_id)} 兜底同一退款单内不会重复同一明细。
 */
@Data
@TableName("refund_record")
public class RefundRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String refundNo;
    private Long storeId;
    private Long orderId;
    private String orderNo;
    private Long paymentId;
    /** 1 整单退款 2 单品退款，见 RefundType。 */
    private Integer refundType;
    private BigDecimal amount;
    private String reason;
    /** 0 待审核 1 已通过 2 已驳回，见 RefundAuditStatus。 */
    private Integer auditStatus;
    private Long applyUserId;
    private Long auditUserId;
    private LocalDateTime auditAt;
    /** 审核备注（驳回原因）；I-14 新增列。 */
    private String auditRemark;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}