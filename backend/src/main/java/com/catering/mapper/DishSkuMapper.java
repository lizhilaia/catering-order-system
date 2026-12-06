package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.DishSku;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface DishSkuMapper extends BaseMapper<DishSku> {

    /**
     * 下单时的条件扣减：库存足、门店对、规格启用且未删才扣。
     * <p>
     * 这是库存的<b>硬保证</b>——Redis 预扣只是快路上的原子闸门，真正防止超卖的是这条
     * {@code stock >= quantity} 的原子更新。返回 0 行说明「不够扣」或「规格已不可售」，
     * 由调用方复查区分 4003 与 4001。
     * <p>
     * 原生 {@code @Update} 不走 MyBatis-Plus 的逻辑删除与多租户注入，因此 status/deleted 必须显式写进 SQL。
     */
    @Update("UPDATE dish_sku SET stock = stock - #{quantity}, updated_at = NOW() "
            + "WHERE id = #{skuId} AND store_id = #{storeId} AND stock >= #{quantity} "
            + "AND status = 1 AND deleted = 0")
    int deductStock(@Param("storeId") Long storeId, @Param("skuId") Long skuId, @Param("quantity") int quantity);

    /**
     * 退菜 / 减量时的库存加回（I-12）：只认门店与未删，不要求规格仍启用——
     * 菜已下架或规格已停用时，已发生的库存回补仍应落库，否则库存永久少计。
     * <p>
     * 与 {@link #deductStock} 一样走原生 SQL，deleted 条件必须显式写。
     * 返回 0 行只记 warn（调用方不因回补失败而回滚退菜），与 I-06 的 restore 口径一致。
     */
    @Update("UPDATE dish_sku SET stock = stock + #{quantity}, updated_at = NOW() "
            + "WHERE id = #{skuId} AND store_id = #{storeId} AND deleted = 0")
    int addStock(@Param("storeId") Long storeId, @Param("skuId") Long skuId, @Param("quantity") int quantity);
}
