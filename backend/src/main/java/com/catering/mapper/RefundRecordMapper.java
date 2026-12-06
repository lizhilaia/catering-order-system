package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.RefundRecord;
import org.apache.ibatis.annotations.Mapper;

/** 退款记录 mapper（I-14）。表已在 sql/schema.sql，本类不加自定义 SQL。 */
@Mapper
public interface RefundRecordMapper extends BaseMapper<RefundRecord> {
}