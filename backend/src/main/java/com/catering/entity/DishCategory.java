package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 菜品分类 dish_category。按门店隔离，同店分类名唯一（服务层事务内校验，无物理唯一键）。
 */
@Data
@TableName("dish_category")
public class DishCategory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    /** 总部菜库模板分类主键；0 表示门店自建。 */
    private Long templateId;
    private String categoryName;
    private Integer sortNo;
    /** 1 启用 0 禁用。禁用后不进入顾客端菜单，后台仍可见。 */
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}