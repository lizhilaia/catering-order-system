package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付记录 payment_record（I-12 新建实体；表结构已在 sql/schema.sql，未改 schema）。
 *
 * <h3>与订单金额的关系</h3>
 * {@code amount} 必须等于 {@code biz_order.pay_amount}——两者由结算服务用同一个变量写入，
 * 不信任前端金额。微信/支付宝先落 {@code status=0} 的模拟支付单，演示触发成功或轮询确认后置 1；
 * 现金/银行卡直接落 {@code status=1} 并写 {@code paid_at}。
 *
 * <h3>一单一条已支付记录</h3>
 * 库上没有 {@code (order_id, status)} 唯一键，保证来自代码：结算先做订单
 * {@code UPDATE ... WHERE status=2} 的条件更新，只有拿到行锁并成功改状态的那一笔才插入已支付记录；
 * 桌台行锁把同一桌的结算串行化。契约测试断言「status=1 恰好一条」。
 */
@Data
@TableName("payment_record")
public class PaymentRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String payNo;
    private Long storeId;
    private Long orderId;
    private String orderNo;
    /** 1 微信 2 支付宝 3 现金 4 银行卡，见 PaymentMethod。 */
    private Integer method;
    private BigDecimal amount;
    /** 0 待支付 1 已支付 2 已关闭，见 PaymentStatus。 */
    private Integer status;
    private Long operatorId;
    private LocalDateTime paidAt;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}