package com.catering.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.catering.entity.SysUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 按主键取账号快照，<b>不过滤 {@code deleted}</b>（I-13 小票收银员回退链）。
     * <p>
     * {@link BaseMapper#selectById} 会被 {@code @TableLogic} 追加 {@code deleted=0}：
     * 收银员账号被软删/停用后， settlement 时写入的 {@code payment_record.operator_id} 就查不到人，
     * 小票上的「收银员」会退化。这里只取展示所需的姓名与用户名，不返回口令等敏感字段。
     */
    @Select("SELECT id, username, real_name FROM sys_user WHERE id = #{id}")
    SysUser selectRawById(@Param("id") Long id);
}