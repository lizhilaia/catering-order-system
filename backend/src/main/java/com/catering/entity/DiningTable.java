package com.catering.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 桌台 dining_table。status 取值见 com.catering.common.DiningTableStatus，由业务流程写入，I-03 不修改。
 * 二维码内容不入库——由接口按 storeId + tableId 实时签名生成，避免库里留下过期签名。
 */
@Data
@TableName("dining_table")
public class DiningTable {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;
    private String tableNo;
    private String area;
    private Integer status;
    private Integer seats;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}