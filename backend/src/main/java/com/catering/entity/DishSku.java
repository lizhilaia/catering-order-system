package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 菜品规格 dish_sku。每个菜品至少保留一条未删除规格（服务层在删除与全量保存两条路径上校验）。
 * <p>
 * 删除为逻辑删除：I-06 的 order_item 会引用 sku_id，物理删会让历史订单查不到规格；
 * 订单明细另行冗余 sku_name 与成交价，不依赖 SKU 现价。
 */
@Data
@TableName("dish_sku")
public class DishSku {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    /** 总部菜库模板规格主键；0 表示门店自建。 */
    private Long templateId;
    private Long dishId;
    private String skuName;
    private BigDecimal priceExtra;
    /** 库存数量，0 表示该规格售罄；I-04 只输出 soldOut 标记，不做预扣。 */
    private Integer stock;
    private Integer status;
    private Integer sortNo;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}