package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会员余额流水 member_transaction（I-24）。type：1 充值、2 消费、3 退款回补；
 * amount 恒为正数，balance_after 记录变动后的余额快照。
 */
@Data
@TableName("member_transaction")
public class MemberTransaction {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    private Long memberId;
    private Integer type;
    private BigDecimal amount;
    private BigDecimal balanceAfter;
    private Long orderId;
    private String orderNo;
    private String refundNo;
    private Long operatorId;
    private String operatorName;
    private String remark;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
