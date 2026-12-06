package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.BizOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BizOrderMapper extends BaseMapper<BizOrder> {

    /**
     * 当日该前缀下最大的订单号，用于发号器冷启动播种（Redis 键不存在时）。
     * <p>
     * 刻意<b>不过滤 deleted</b>：逻辑删除的订单号仍然占用 uk_order_no，播种时把它算进去才不会重新发出同一个号。
     * 自定义 SQL 不走 MyBatis-Plus 的逻辑删除注入，这里也无需担心被自动加条件。
     * <p>
     * 长度限定 {@code > 前缀长度}：防止一个门店编码是另一个的前缀时（如 S01 与 S011），
     * 把别家门店的订单号也当成自己的最大号。
     */
    @Select("SELECT MAX(order_no) FROM biz_order WHERE order_no LIKE CONCAT(#{prefix}, '%') "
            + "AND CHAR_LENGTH(order_no) > CHAR_LENGTH(#{prefix})")
    String selectMaxOrderNo(@Param("prefix") String prefix);
}
