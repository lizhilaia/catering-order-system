package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.PaymentRecord;
import org.apache.ibatis.annotations.Mapper;

/** 支付记录 mapper（I-12）。表已在 sql/schema.sql，本类不加自定义 SQL。 */
@Mapper
public interface PaymentRecordMapper extends BaseMapper<PaymentRecord> {
}