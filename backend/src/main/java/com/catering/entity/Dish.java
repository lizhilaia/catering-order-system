package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 菜品 dish。价格 price 为基础价，实际售价 = price + 所选 SKU 的 priceExtra。
 * <p>
 * 售罄不落库：由该菜品所有启用 SKU 的库存派生（全为 0 即 soldOut），避免出现
 * 「sold_out=0 但库存为 0」的第二真相。
 */
@Data
@TableName("dish")
public class Dish {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    /** 总部菜库模板菜品主键；0 表示门店自建（总部模板行本身 storeId=0 且 templateId=0）。 */
    private Long templateId;
    private Long categoryId;
    private String dishName;
    private String imageUrl;
    private BigDecimal price;
    private String unit;
    private String description;
    /** 1 上架 0 下架。下架不进顾客端列表，后台仍可见。 */
    private Integer status;
    private Integer sortNo;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}