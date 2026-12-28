-- ============================================================================
-- 连锁餐饮点单系统 · 建表脚本
-- 目标库：MySQL 8.0+，字符集 utf8mb4
-- 默认库名：catering_order_dev（如需改用其他库，替换本文件中的库名三处即可）
-- 说明：
--   1. 本脚本只建表，不含任何 DROP / TRUNCATE，可对已有库安全重复执行。
--   2. 需要清空重建时使用 sql/reset_dev.sql（仅限开发库）。
--   3. 按任务书 5.2 条：业务表统一含 store_id、created_at、updated_at、deleted；
--      金额统一 decimal(10,2)，不使用浮点；不使用物理外键，关联完整性由服务层保证。
--   4. 主键使用自增 BIGINT；订单号单独生成，规则为 门店编码 + yyyyMMdd + 四位序号。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS `catering_order_dev`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE `catering_order_dev`;

-- ---------------------------------------------------------------------------
-- 1. sys_role 角色定义
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_role` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `role_code`   VARCHAR(32)  NOT NULL COMMENT '角色编码：HQ_ADMIN-总部管理员 MANAGER-店长 CASHIER-收银员',
    `role_name`   VARCHAR(64)  NOT NULL COMMENT '角色名称',
    `permission`  VARCHAR(512) NOT NULL DEFAULT '' COMMENT '权限标识，逗号分隔',
    `status`      TINYINT      NOT NULL DEFAULT 1 COMMENT '状态：1 启用 0 禁用',
    `store_id`    BIGINT       NOT NULL DEFAULT 0 COMMENT '门店标识，0 表示总部级全局数据',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_code` (`role_code`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '角色定义';

-- ---------------------------------------------------------------------------
-- 2. store 门店
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `store` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_code`   VARCHAR(16)  NOT NULL COMMENT '门店编码，全局唯一，用于生成订单号',
    `store_name`   VARCHAR(64)  NOT NULL COMMENT '门店名称',
    `address`      VARCHAR(255) NOT NULL DEFAULT '' COMMENT '门店地址',
    `phone`        VARCHAR(20)  NOT NULL DEFAULT '' COMMENT '联系电话',
    `business_status` TINYINT   NOT NULL DEFAULT 1 COMMENT '营业状态：1 营业中 0 已停业',
    `store_id`     BIGINT       NOT NULL DEFAULT 0 COMMENT '门店标识，门店表自身填本店主键',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`      TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_store_code` (`store_code`),
    KEY `idx_store_status` (`business_status`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '门店';

-- ---------------------------------------------------------------------------
-- 3. sys_user 员工账号
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username`    VARCHAR(64)  NOT NULL COMMENT '登录用户名',
    `password`    VARCHAR(100) NOT NULL COMMENT 'BCrypt 加盐哈希，禁止明文',
    `real_name`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '员工姓名',
    `phone`       VARCHAR(20)  NOT NULL DEFAULT '' COMMENT '手机号',
    `role_code`   VARCHAR(32)  NOT NULL COMMENT '角色编码，关联 sys_role.role_code',
    `store_id`    BIGINT       NOT NULL DEFAULT 0 COMMENT '所属门店标识，0 表示总部账号',
    `status`      TINYINT      NOT NULL DEFAULT 1 COMMENT '状态：1 启用 0 停用',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    KEY `idx_user_store` (`store_id`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '员工账号';

-- ---------------------------------------------------------------------------
-- 4. dining_table 桌台
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `dining_table` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT       NOT NULL COMMENT '门店标识',
    `table_no`    VARCHAR(16)  NOT NULL COMMENT '桌号，门店内唯一',
    `area`        VARCHAR(32)  NOT NULL DEFAULT '默认区域' COMMENT '区域',
    `status`      TINYINT      NOT NULL DEFAULT 0 COMMENT '桌台状态：0 空闲 1 已开台 2 已下单 3 待结账 4 待清台',
    `seats`       INT          NOT NULL DEFAULT 4 COMMENT '座位数',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_table_store_no` (`store_id`, `table_no`),
    KEY `idx_table_store_status` (`store_id`, `status`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '桌台';

-- ---------------------------------------------------------------------------
-- 5. dish_category 菜品分类
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `dish_category` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT       NOT NULL COMMENT '门店标识',
    `template_id`  BIGINT       NOT NULL DEFAULT 0 COMMENT '总部菜库模板分类主键，0 表示门店自建',
    `category_name` VARCHAR(64) NOT NULL COMMENT '分类名称',
    `sort_no`     INT          NOT NULL DEFAULT 0 COMMENT '排序号，升序展示',
    `status`      TINYINT      NOT NULL DEFAULT 1 COMMENT '状态：1 启用 0 禁用',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_category_store` (`store_id`, `sort_no`, `deleted`),
    KEY `idx_category_store_template` (`store_id`, `template_id`, `deleted`),
    -- 同店分类名唯一性由服务层事务内校验，索引只支撑查重与排序（理由同 dish）
    KEY `idx_category_store_name` (`store_id`, `category_name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '菜品分类';

-- ---------------------------------------------------------------------------
-- 6. dish 菜品
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `dish` (
    `id`          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT        NOT NULL COMMENT '门店标识',
    `template_id`  BIGINT        NOT NULL DEFAULT 0 COMMENT '总部菜库模板菜品主键，0 表示门店自建',
    `category_id` BIGINT        NOT NULL COMMENT '分类主键，关联 dish_category.id',
    `dish_name`   VARCHAR(64)   NOT NULL COMMENT '菜品名称',
    `image_url`   VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '菜品图片地址',
    `price`       DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '基础价格（元）',
    `unit`        VARCHAR(16)   NOT NULL DEFAULT '份' COMMENT '销售单位，如 份/例/斤',
    `description` VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '菜品简介',
    `status`      TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1 上架 0 下架',
    `sort_no`     INT           NOT NULL DEFAULT 0 COMMENT '排序号',
    `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_dish_store_category` (`store_id`, `category_id`, `deleted`),
    KEY `idx_dish_store_template` (`store_id`, `template_id`, `deleted`),
    KEY `idx_dish_store_status` (`store_id`, `status`, `deleted`),
    -- 同店菜名唯一性由服务层事务内校验；deleted 参与索引会使「第二次软删同名」撞唯一键，
    -- 故此处只建普通索引支撑按名查重与列表排序
    KEY `idx_dish_store_name` (`store_id`, `dish_name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '菜品';

-- ---------------------------------------------------------------------------
-- 7. dish_sku 菜品规格
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `dish_sku` (
    `id`          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT        NOT NULL COMMENT '门店标识',
    `template_id`  BIGINT        NOT NULL DEFAULT 0 COMMENT '总部菜库模板规格主键，0 表示门店自建',
    `dish_id`     BIGINT        NOT NULL COMMENT '菜品主键，关联 dish.id',
    `sku_name`    VARCHAR(64)   NOT NULL COMMENT '规格名称，如 大份微辣',
    `price_extra` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '规格加价（元），叠加在菜品基础价上',
    `stock`       INT           NOT NULL DEFAULT 0 COMMENT '库存数量，0 表示售罄（I-04 只输出 soldOut 标记，不预扣）',
    `status`      TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1 启用 0 禁用',
    `sort_no`     INT           NOT NULL DEFAULT 0 COMMENT '排序号，同菜品内升序',
    `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除（订单明细将引用 sku_id，不物理删）',
    PRIMARY KEY (`id`),
    KEY `idx_sku_dish` (`dish_id`, `deleted`),
    KEY `idx_sku_store` (`store_id`, `deleted`),
    KEY `idx_sku_store_template` (`store_id`, `template_id`, `deleted`),
    KEY `idx_sku_dish_sort` (`dish_id`, `deleted`, `sort_no`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '菜品规格';

-- ---------------------------------------------------------------------------
-- 8. biz_order 订单
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `biz_order` (
    `id`            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `order_no`      VARCHAR(32)   NOT NULL COMMENT '订单号：门店编码 + yyyyMMdd + 四位序号',
    `store_id`      BIGINT        NOT NULL COMMENT '门店标识',
    `table_id`      BIGINT        NOT NULL COMMENT '桌台主键，关联 dining_table.id',
    `table_no`      VARCHAR(16)   NOT NULL DEFAULT '' COMMENT '桌号快照',
    `source`        TINYINT       NOT NULL DEFAULT 1 COMMENT '订单来源：1 扫码 2 前台',
    `status`        TINYINT       NOT NULL DEFAULT 0 COMMENT '订单状态：0 待接单 1 制作中 2 已出餐 3 已结账 4 已取消 5 已退款',
    `guest_count`   INT           NOT NULL DEFAULT 1 COMMENT '就餐人数',
    `total_amount`  DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '菜品合计金额（元）',
    `discount_amount` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '优惠金额（元）',
    `pay_amount`    DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '应收金额（元）',
    `remark`        VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '订单备注',
    `idempotent_key` VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '客户端幂等键，防止重复提交',
    `accepted_at`   DATETIME      NULL DEFAULT NULL COMMENT '接单时间',
    `ready_at`      DATETIME      NULL DEFAULT NULL COMMENT '出餐时间',
    `settled_at`    DATETIME      NULL DEFAULT NULL COMMENT '结账时间',
    `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下单时间',
    `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    UNIQUE KEY `uk_order_idempotent` (`idempotent_key`),
    KEY `idx_order_store_created` (`store_id`, `created_at`),
    KEY `idx_order_store_status` (`store_id`, `status`, `created_at`),
    KEY `idx_order_table` (`store_id`, `table_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '订单';

-- ---------------------------------------------------------------------------
-- 9. order_item 订单明细
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `order_item` (
    `id`          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT        NOT NULL COMMENT '门店标识',
    `order_id`    BIGINT        NOT NULL COMMENT '订单主键，关联 biz_order.id',
    `order_no`    VARCHAR(32)   NOT NULL COMMENT '订单号快照',
    `dish_id`     BIGINT        NOT NULL COMMENT '菜品主键，关联 dish.id',
    `dish_name`   VARCHAR(64)   NOT NULL COMMENT '菜品名称快照',
    `sku_id`      BIGINT        NOT NULL DEFAULT 0 COMMENT '规格主键，关联 dish_sku.id，0 表示无规格',
    `sku_name`    VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '规格名称快照',
    `price`       DECIMAL(10,2) NOT NULL COMMENT '成交单价（基础价 + 规格加价）',
    `quantity`    INT           NOT NULL DEFAULT 1 COMMENT '数量',
    `amount`      DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '小计金额（元）',
    `remark`      VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '菜品备注',
    `status`      TINYINT       NOT NULL DEFAULT 0 COMMENT '明细状态：0 待制作 1 制作中 2 已出餐 3 已退',
    `created_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_item_order` (`order_id`),
    KEY `idx_item_store_dish` (`store_id`, `dish_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '订单明细';

-- ---------------------------------------------------------------------------
-- 10. payment_record 支付记录
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `payment_record` (
    `id`            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `pay_no`        VARCHAR(32)   NOT NULL COMMENT '支付单号，模拟支付单',
    `store_id`      BIGINT        NOT NULL COMMENT '门店标识',
    `order_id`      BIGINT        NOT NULL COMMENT '订单主键，关联 biz_order.id',
    `order_no`      VARCHAR(32)   NOT NULL COMMENT '订单号快照',
    `method`        TINYINT       NOT NULL DEFAULT 1 COMMENT '支付方式：1 微信 2 支付宝 3 现金 4 银行卡 5 会员储值',
    `amount`        DECIMAL(10,2) NOT NULL COMMENT '支付金额（元）',
    `status`        TINYINT       NOT NULL DEFAULT 0 COMMENT '支付状态：0 待支付 1 已支付 2 已关闭',
    `operator_id`   BIGINT        NOT NULL DEFAULT 0 COMMENT '收银员账号主键',
    `paid_at`       DATETIME      NULL DEFAULT NULL COMMENT '支付完成时间',
    `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_pay_no` (`pay_no`),
    KEY `idx_pay_order` (`order_id`),
    KEY `idx_pay_store_created` (`store_id`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '支付记录';

-- ---------------------------------------------------------------------------
-- 11. refund_record 退款记录
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `refund_record` (
    `id`              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `refund_no`       VARCHAR(32)   NOT NULL COMMENT '退款单号',
    `store_id`        BIGINT        NOT NULL COMMENT '门店标识',
    `order_id`        BIGINT        NOT NULL COMMENT '订单主键，关联 biz_order.id',
    `order_no`        VARCHAR(32)   NOT NULL COMMENT '订单号快照',
    `payment_id`      BIGINT        NOT NULL DEFAULT 0 COMMENT '原支付记录主键',
    `refund_type`     TINYINT       NOT NULL DEFAULT 1 COMMENT '退款类型：1 整单退款 2 单品退款',
    `amount`          DECIMAL(10,2) NOT NULL COMMENT '退款金额（元）',
    `reason`          VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '退款原因',
    `audit_status`    TINYINT       NOT NULL DEFAULT 0 COMMENT '审核状态：0 待审核 1 已通过 2 已驳回',
    `apply_user_id`   BIGINT        NOT NULL DEFAULT 0 COMMENT '申请人账号主键',
    `audit_user_id`   BIGINT        NOT NULL DEFAULT 0 COMMENT '审核人账号主键',
    `audit_at`        DATETIME      NULL DEFAULT NULL COMMENT '审核时间',
    `audit_remark`    VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '审核备注（驳回原因）',
    `created_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`         TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_refund_no` (`refund_no`),
    KEY `idx_refund_order` (`order_id`),
    KEY `idx_refund_store_status` (`store_id`, `audit_status`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '退款记录';

-- ---------------------------------------------------------------------------
-- 11.1 refund_item 退款明细（I-14 新增；单品退款与整单退款都按明细落一行，Σ amount = refund_record.amount）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `refund_item` (
    `id`            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `refund_id`     BIGINT        NOT NULL COMMENT '退款记录主键，关联 refund_record.id',
    `order_item_id` BIGINT        NOT NULL COMMENT '订单明细主键，关联 order_item.id',
    `store_id`      BIGINT        NOT NULL COMMENT '门店标识',
    `amount`        DECIMAL(10,2) NOT NULL COMMENT '该明细退款金额（元）',
    `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_refund_item` (`refund_id`, `order_item_id`),
    KEY `idx_refund_item_order_item` (`order_item_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '退款明细';

-- ---------------------------------------------------------------------------
-- 12. shift_record 交班记录
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `shift_record` (
    `id`              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `shift_no`        VARCHAR(32)   NOT NULL COMMENT '班次号',
    `store_id`        BIGINT        NOT NULL COMMENT '门店标识',
    `cashier_id`      BIGINT        NOT NULL COMMENT '收银员账号主键',
    `start_time`      DATETIME      NOT NULL COMMENT '班次开始时间',
    `end_time`        DATETIME      NULL DEFAULT NULL COMMENT '班次结束时间',
    `cash_amount`     DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '现金收款合计（元）',
    `online_amount`   DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '线上收款合计（元）',
    `refund_amount`   DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '退款合计（元）',
    `discount_amount` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '本班优惠合计（元）',
    `order_count`     INT           NOT NULL DEFAULT 0 COMMENT '本班订单数',
    `status`          TINYINT       NOT NULL DEFAULT 0 COMMENT '班次状态：0 进行中 1 已交班',
    `created_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`         TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_shift_no` (`shift_no`),
    KEY `idx_shift_store_time` (`store_id`, `start_time`),
    KEY `idx_shift_cashier` (`cashier_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '交班记录';

-- ---------------------------------------------------------------------------
-- 13. operation_log 操作日志
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `operation_log` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT       NOT NULL DEFAULT 0 COMMENT '门店标识',
    `user_id`     BIGINT       NOT NULL DEFAULT 0 COMMENT '操作人账号主键',
    `username`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '操作人用户名快照',
    `action`      VARCHAR(64)  NOT NULL COMMENT '动作，如 ORDER_CREATE、ORDER_SETTLE',
    `object_type` VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '对象类型，如 biz_order',
    `object_id`   BIGINT       NOT NULL DEFAULT 0 COMMENT '业务主键',
    `detail`      VARCHAR(512) NOT NULL DEFAULT '' COMMENT '操作详情',
    `ip`          VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '请求来源 IP',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_log_store_created` (`store_id`, `created_at`),
    KEY `idx_log_object` (`object_type`, `object_id`),
    KEY `idx_log_user` (`user_id`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '操作日志';

-- ---------------------------------------------------------------------------
-- 14. order_review 订单评价（一行订单至多一条评价，结账后可评）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `order_review` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`    BIGINT       NOT NULL COMMENT '门店标识',
    `order_id`    BIGINT       NOT NULL COMMENT '订单主键，关联 biz_order.id',
    `order_no`    VARCHAR(32)  NOT NULL COMMENT '订单号快照',
    `table_id`    BIGINT       NOT NULL DEFAULT 0 COMMENT '桌台主键',
    `table_no`    VARCHAR(16)  NOT NULL DEFAULT '' COMMENT '桌号快照',
    `rating`      TINYINT      NOT NULL COMMENT '评分：1-5 星',
    `content`     VARCHAR(500) NOT NULL DEFAULT '' COMMENT '评价内容',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评价时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_review_order` (`order_id`),
    KEY `idx_review_store_created` (`store_id`, `created_at`),
    KEY `idx_review_store_rating` (`store_id`, `rating`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '订单评价';

-- ---------------------------------------------------------------------------
-- 15. member 会员（I-24：会员按门店隔离，手机号仅店内唯一；不提供删除接口，只停用）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `member` (
    `id`             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`       BIGINT        NOT NULL COMMENT '门店标识',
    `phone`          VARCHAR(20)   NOT NULL COMMENT '手机号（11 位，同店唯一）',
    `name`           VARCHAR(32)   NOT NULL COMMENT '会员姓名',
    `balance`        DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '余额（元）',
    `total_recharge` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '累计充值（元）',
    `total_pay`      DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '累计净消费（元，退款回补同额回退）',
    `status`         TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1 正常 0 停用',
    `created_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开卡时间',
    `updated_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`        TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_member_store_phone` (`store_id`, `phone`),
    KEY `idx_member_store_status` (`store_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '会员';

-- ---------------------------------------------------------------------------
-- 16. member_transaction 会员余额流水（I-24：1 充值 2 消费 3 退款回补，金额恒为正数）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `member_transaction` (
    `id`            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `store_id`      BIGINT        NOT NULL COMMENT '门店标识',
    `member_id`     BIGINT        NOT NULL COMMENT '会员主键，关联 member.id',
    `type`          TINYINT       NOT NULL COMMENT '流水类型：1 充值 2 消费 3 退款回补',
    `amount`        DECIMAL(10,2) NOT NULL COMMENT '变动金额（正数，元）',
    `balance_after` DECIMAL(10,2) NOT NULL COMMENT '变动后余额（元）',
    `order_id`      BIGINT        NOT NULL DEFAULT 0 COMMENT '订单主键（消费/退款回补）',
    `order_no`      VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '订单号快照',
    `refund_no`     VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '退款单号快照（退款回补）',
    `operator_id`   BIGINT        NOT NULL DEFAULT 0 COMMENT '操作人账号主键',
    `operator_name` VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '操作人姓名快照',
    `remark`        VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '备注',
    `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
    `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_mtx_member_created` (`member_id`, `created_at`),
    KEY `idx_mtx_store_created` (`store_id`, `created_at`),
    KEY `idx_mtx_order` (`order_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '会员余额流水';