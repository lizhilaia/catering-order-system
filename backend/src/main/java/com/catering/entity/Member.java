package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会员 member（I-24）。按门店隔离：手机号仅店内唯一（uk_member_store_phone），两店可同号；
 * 不提供删除接口，只停用（status 0/1）。
 */
@Data
@TableName("member")
public class Member {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    private String phone;
    private String name;
    /** 当前余额（元）。 */
    private BigDecimal balance;
    /** 累计充值（元），仅模拟充值累加。 */
    private BigDecimal totalRecharge;
    /** 累计净消费（元）：余额支付累加、退款回补同额回退。 */
    private BigDecimal totalPay;
    /** 状态：1 正常 0 停用。 */
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
