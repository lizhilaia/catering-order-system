package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.Member;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 会员 Mapper（I-24）。金额变动一律用条件更新，避免读改写竞态：
 * 余额支付的「余额足够且启用」由 {@link #deductBalance} 的 WHERE 条件兜底，并发不超扣、余额不会为负。
 */
@Mapper
public interface MemberMapper extends BaseMapper<Member> {

    /** 余额支付条件扣减：余额足够且会员启用才扣；rows=0 由上层区分「会员不可用」与「余额不足」。 */
    @Update("UPDATE member SET balance = balance - #{amount}, total_pay = total_pay + #{amount}, updated_at = NOW() "
            + "WHERE id = #{id} AND store_id = #{storeId} AND status = 1 AND deleted = 0 AND balance >= #{amount}")
    int deductBalance(@Param("id") Long id, @Param("storeId") Long storeId, @Param("amount") BigDecimal amount);

    /** 模拟充值：仅启用会员可充，余额与累计充值同额累加。 */
    @Update("UPDATE member SET balance = balance + #{amount}, total_recharge = total_recharge + #{amount}, "
            + "updated_at = NOW() "
            + "WHERE id = #{id} AND store_id = #{storeId} AND status = 1 AND deleted = 0")
    int recharge(@Param("id") Long id, @Param("storeId") Long storeId, @Param("amount") BigDecimal amount);

    /**
     * 退款回补：余额同额回补、累计净消费 total_pay 同额回退（下限 0，保持净消费口径）。
     * 不限制 status：已停用会员的退款也应退回余额。
     */
    @Update("UPDATE member SET balance = balance + #{amount}, "
            + "total_pay = GREATEST(total_pay - #{amount}, 0), updated_at = NOW() "
            + "WHERE id = #{id} AND store_id = #{storeId} AND deleted = 0")
    int refundToBalance(@Param("id") Long id, @Param("storeId") Long storeId, @Param("amount") BigDecimal amount);
}
