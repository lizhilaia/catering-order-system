-- ============================================================================
-- 连锁餐饮点单系统 · 演示增强数据（仅开发库，配合 init_data.sql 使用）
-- 前置：先执行 sql/init_data.sql（本脚本依赖其中 2 门店 / 3 桌台 / 8 菜品 / 4 账号）
-- 入口：sql/reset_dev.sql 会依次执行 schema.sql -> init_data.sql -> demo_data.sql
-- 说明：
--   * 本文件不参与契约测试基线；测试库只导入 schema.sql + init_data.sql。
--   * 日期相对 CURDATE() 生成（今天/昨天/.../6 天前），任何时候执行都能呈现"最近一周"数据。
--   * 内容：二号店账号 manager02/cashier02、两店扩展桌台与菜单、总部菜库模板、
--     22 笔订单（待接单/制作中/已出餐待结账/已结账/已取消/已退款）、支付单、
--     评价 12 条、整单退款 1 笔（已通过）+ 单品退款 1 笔（待审核）、已交班记录 4 条。
--   * 演示账号：二号店新增 manager02 / Store@123（店长）、cashier02 / Cashier@123（收银员）。
-- ============================================================================

USE `catering_order_dev`;
SET NAMES utf8mb4;

SET @s1 = (SELECT `id` FROM `store` WHERE `store_code` = 'S001' AND `deleted` = 0);
SET @s2 = (SELECT `id` FROM `store` WHERE `store_code` = 'S002' AND `deleted` = 0);
SET @u_manager1 = (SELECT `id` FROM `sys_user` WHERE `username` = 'manager01');
SET @u_cashier1 = (SELECT `id` FROM `sys_user` WHERE `username` = 'cashier01');

-- ---------------------------------------------------------------------------
-- 1. 二号店演示账号（口令哈希与一号店同角色账号一致）
-- ---------------------------------------------------------------------------
INSERT INTO `sys_user` (`username`, `password`, `real_name`, `phone`, `role_code`, `store_id`, `status`)
SELECT 'manager02', '$2a$10$X3y2ZBBGdHgu6xV775UiHe3v/Nv63OIGmmgkGpTiWAp8I0SQolM56', '赵店长', '13800000012', 'MANAGER', @s2, 1
UNION ALL
SELECT 'cashier02', '$2a$10$sCLgrKZv/vIup.r8a5/g1.NjxF5Jm4DtjkshzVxijJ96Oy61PofSG', '周收银', '13800000013', 'CASHIER', @s2, 1;
SET @u_manager2 = (SELECT `id` FROM `sys_user` WHERE `username` = 'manager02');
SET @u_cashier2 = (SELECT `id` FROM `sys_user` WHERE `username` = 'cashier02');

-- ---------------------------------------------------------------------------
-- 2. 桌台扩展：S001 A01-A06（大厅/靠窗/包间），S002 B01-B04
--    当前状态：A01/A02/A03/A06 空闲，A04 已下单（制作中），A05 待结账，B01/B02/B03 空闲，B04 已下单（待接单）
-- ---------------------------------------------------------------------------
SET @t_a03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A03');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s1, 'A03', '大厅', 0, 4 FROM DUAL
WHERE @t_a03 IS NULL;
SET @t_a03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A03');

SET @t_a04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A04');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s1, 'A04', '大厅', 0, 4 FROM DUAL
WHERE @t_a04 IS NULL;
SET @t_a04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A04');

SET @t_a05 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A05');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s1, 'A05', '靠窗', 0, 4 FROM DUAL
WHERE @t_a05 IS NULL;
SET @t_a05 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A05');

SET @t_a06 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A06');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s1, 'A06', '包间', 0, 8 FROM DUAL
WHERE @t_a06 IS NULL;
SET @t_a06 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A06');

SET @t_b02 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B02');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s2, 'B02', '大厅', 0, 4 FROM DUAL
WHERE @t_b02 IS NULL;
SET @t_b02 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B02');

SET @t_b03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B03');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s2, 'B03', '大厅', 0, 4 FROM DUAL
WHERE @t_b03 IS NULL;
SET @t_b03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B03');

SET @t_b04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B04');
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT @s2, 'B04', '靠窗', 0, 4 FROM DUAL
WHERE @t_b04 IS NULL;
SET @t_b04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B04');

SET @t_a01 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A01');
SET @t_a02 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A02');
SET @t_a03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A03');
SET @t_a04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A04');
SET @t_a05 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A05');
SET @t_a06 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s1 AND `table_no` = 'A06');
SET @t_b01 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B01');
SET @t_b02 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B02');
SET @t_b03 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B03');
SET @t_b04 = (SELECT `id` FROM `dining_table` WHERE `store_id` = @s2 AND `table_no` = 'B04');

-- 当前桌台状态与在途订单保持一致
UPDATE `dining_table` SET `status` = 0 WHERE `store_id` = @s1 AND `table_no` IN ('A01','A02','A03','A06');
UPDATE `dining_table` SET `status` = 2 WHERE `store_id` = @s1 AND `table_no` = 'A04';
UPDATE `dining_table` SET `status` = 3 WHERE `store_id` = @s1 AND `table_no` = 'A05';
UPDATE `dining_table` SET `status` = 0 WHERE `store_id` = @s2 AND `table_no` IN ('B01','B02','B03');
UPDATE `dining_table` SET `status` = 2 WHERE `store_id` = @s2 AND `table_no` = 'B04';

-- ---------------------------------------------------------------------------
-- 3. 扩展菜单（S001 补饮品/汤羹与热菜凉菜主食；S002 补招牌/饮品/主食）
--    既有 init_data 菜品保持原样（含售罄样例鱼香肉丝、下架样例糖醋里脊）
-- ---------------------------------------------------------------------------
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT @s1, '饮品', 4, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = @s1 AND cx.`category_name` = '饮品' AND cx.`deleted` = 0);
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT @s1, '汤羹', 5, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = @s1 AND cx.`category_name` = '汤羹' AND cx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '麻婆豆腐', 14.00, '份', '麻辣鲜香，下饭首选', 1, 4
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '热菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '麻婆豆腐' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '麻婆豆腐' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '水煮牛肉', 38.00, '份', '嫩牛肉配秘制红油，微辣', 1, 5
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '热菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '水煮牛肉' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '水煮牛肉' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '回锅肉', 26.00, '份', '经典川味回锅肉，肥而不腻', 1, 6
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '热菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '回锅肉' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '回锅肉' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '干锅花菜', 22.00, '份', '干锅花菜，香辣爽脆', 1, 7
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '热菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '干锅花菜' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '干锅花菜' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '口水鸡', 18.00, '份', '红油口水鸡，麻辣鲜香', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '凉菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '口水鸡' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '口水鸡' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '凉拌木耳', 10.00, '份', '爽脆木耳，酸辣开胃', 1, 3
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '凉菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '凉拌木耳' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '凉拌木耳' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '葱油拌面', 12.00, '份', '葱香浓郁，简单美味', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '主食' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '葱油拌面' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '葱油拌面' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '米饭', 2.00, '碗', '东北大米，现蒸现卖', 1, 3
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '主食' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '米饭' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '米饭' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '鲜榨橙汁', 12.00, '杯', '新鲜现榨，无添加', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '鲜榨橙汁' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '鲜榨橙汁' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 150, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '柠檬可乐', 6.00, '杯', '冰爽解腻', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '柠檬可乐' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '柠檬可乐' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 150, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '酸梅汤', 6.00, '杯', '古法熬制，冰镇更佳', 1, 3
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '酸梅汤' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '酸梅汤' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 150, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '番茄蛋汤', 10.00, '份', '家常番茄蛋花汤', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '汤羹' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '番茄蛋汤' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '番茄蛋汤' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s1, c.`id`, '紫菜蛋花汤', 8.00, '份', '清淡鲜美', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s1 AND c.`category_name` = '汤羹' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s1 AND dx.`dish_name` = '紫菜蛋花汤' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s1 AND `dish_name` = '紫菜蛋花汤' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s1, @dish_id, '默认', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '默认' AND kx.`deleted` = 0);

INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT @s2, '二号店·主食', 3, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = @s2 AND cx.`category_name` = '二号店·主食' AND cx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '香辣烤鱼', 58.00, '份', '门店招牌烤鱼，香辣入味', 1, 3
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·招牌' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '香辣烤鱼' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '香辣烤鱼' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '小炒黄牛肉', 42.00, '份', '鲜嫩黄牛肉，大火快炒', 1, 4
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·招牌' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '小炒黄牛肉' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '小炒黄牛肉' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '干锅虾', 48.00, '份', '香辣干锅虾，虾肉弹嫩', 1, 5
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·招牌' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '干锅虾' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '干锅虾' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '鲜榨西瓜汁', 10.00, '杯', '现榨西瓜汁，清甜解辣', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '鲜榨西瓜汁' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '鲜榨西瓜汁' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 150, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '柠檬红茶', 8.00, '杯', '清爽柠檬红茶', 1, 3
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '柠檬红茶' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '柠檬红茶' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 150, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '蛋炒饭', 12.00, '份', '粒粒分明蛋炒饭', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·主食' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '蛋炒饭' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '蛋炒饭' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT @s2, c.`id`, '阳春面', 10.00, '份', '清汤阳春面', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = @s2 AND c.`category_name` = '二号店·主食' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = @s2 AND dx.`dish_name` = '阳春面' AND dx.`deleted` = 0);
SET @dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = @s2 AND `dish_name` = '阳春面' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT @s2, @dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

-- ---------------------------------------------------------------------------
-- 4. 总部统一菜库模板（store_id = 0；可在管理端「总部菜库（模板）」查看/下发）
-- ---------------------------------------------------------------------------
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT 0, '总部·招牌菜', 1, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = 0 AND cx.`category_name` = '总部·招牌菜' AND cx.`deleted` = 0);
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT 0, '总部·主食', 2, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = 0 AND cx.`category_name` = '总部·主食' AND cx.`deleted` = 0);
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT 0, '总部·饮品', 3, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `dish_category` cx WHERE cx.`store_id` = 0 AND cx.`category_name` = '总部·饮品' AND cx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT 0, c.`id`, '招牌红烧肉', 36.00, '份', '总部统一菜库模板：肥而不腻的招牌红烧肉', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = 0 AND c.`category_name` = '总部·招牌菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = 0 AND dx.`dish_name` = '招牌红烧肉' AND dx.`deleted` = 0);
SET @tpl_dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = 0 AND `dish_name` = '招牌红烧肉' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT 0, @tpl_dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @tpl_dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @tpl_dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT 0, c.`id`, '清蒸鲈鱼', 48.00, '份', '总部统一菜库模板：清蒸鲈鱼，鲜嫩少刺', 1, 2
FROM `dish_category` c
WHERE c.`store_id` = 0 AND c.`category_name` = '总部·招牌菜' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = 0 AND dx.`dish_name` = '清蒸鲈鱼' AND dx.`deleted` = 0);
SET @tpl_dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = 0 AND `dish_name` = '清蒸鲈鱼' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT 0, @tpl_dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @tpl_dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @tpl_dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT 0, c.`id`, '招牌牛肉面', 22.00, '份', '总部统一菜库模板：大块牛肉，汤浓面劲', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = 0 AND c.`category_name` = '总部·主食' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = 0 AND dx.`dish_name` = '招牌牛肉面' AND dx.`deleted` = 0);
SET @tpl_dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = 0 AND `dish_name` = '招牌牛肉面' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT 0, @tpl_dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @tpl_dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @tpl_dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT 0, c.`id`, '鲜榨橙汁', 12.00, '杯', '总部统一菜库模板：新鲜现榨橙汁', 1, 1
FROM `dish_category` c
WHERE c.`store_id` = 0 AND c.`category_name` = '总部·饮品' AND c.`deleted` = 0
  AND NOT EXISTS (SELECT 1 FROM `dish` dx WHERE dx.`store_id` = 0 AND dx.`dish_name` = '鲜榨橙汁' AND dx.`deleted` = 0);
SET @tpl_dish_id = (SELECT `id` FROM `dish` WHERE `store_id` = 0 AND `dish_name` = '鲜榨橙汁' AND `deleted` = 0);
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT 0, @tpl_dish_id, '标准', 0.00, 100, 1, 1 FROM DUAL
WHERE @tpl_dish_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `dish_sku` kx WHERE kx.`dish_id` = @tpl_dish_id AND kx.`sku_name` = '标准' AND kx.`deleted` = 0);

-- ---------------------------------------------------------------------------
-- 5. 订单与明细（22 笔：S001 15 笔 / S002 7 笔）
-- ---------------------------------------------------------------------------
-- #1 S001 D-0 A01 status=3 total=42.00 pay=40.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0001'), @s1, @t_a01, 'A01', 1, 3, 2,
  42.00, 2.00, 40.00, '少辣', 'demo-S001-0-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:16:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00'));
SET @o1 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '宫保鸡丁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '微辣' AND k.`deleted` = 0
WHERE o.`id` = @o1;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 18.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '扬州炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '大份' AND k.`deleted` = 0
WHERE o.`id` = @o1;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '凉拌黄瓜' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o1;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 4.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o1;

-- #2 S001 D-0 A02 status=3 total=72.00 pay=72.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0002'), @s1, @t_a02, 'A02', 1, 3, 4,
  72.00, 0.00, 72.00, '', 'demo-S001-0-2',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:32:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00'));
SET @o2 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 38.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '水煮牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o2;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '麻婆豆腐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o2;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o2;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o2;

-- #3 S001 D-0 A03 status=4 total=12.00 pay=12.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0003'), @s1, @t_a03, 'A03', 1, 4, 2,
  12.00, 0.00, 12.00, '顾客临时有事取消', 'demo-S001-0-3',
  NULL, NULL, NULL, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00'));
SET @o3 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 8.00, 0, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '凉拌黄瓜' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o3;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 4.00, 0, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o3;

-- #4 S001 D-0 A05 status=2 total=88.00 pay=88.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0004'), @s1, @t_a05, 'A05', 1, 2, 4,
  88.00, 0.00, 88.00, '有小朋友，少放辣', 'demo-S001-0-4',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:06:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00'), NULL, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00'));
SET @o4 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 38.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '水煮牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o4;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 18.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '口水鸡' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o4;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o4;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:18:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o4;

-- #5 S001 D-0 A03 status=3 total=53.00 pay=53.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0005'), @s1, @t_a03, 'A03', 1, 3, 2,
  53.00, 0.00, 53.00, '', 'demo-S001-0-5',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:11:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:22:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00'));
SET @o5 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 26.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '回锅肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o5;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 15.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '扬州炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '小份' AND k.`deleted` = 0
WHERE o.`id` = @o5;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '柠檬可乐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o5;

-- #6 S001 D-0 A04 status=1 total=44.00 pay=44.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0006'), @s1, @t_a04, 'A04', 1, 1, 2,
  44.00, 0.00, 44.00, '', 'demo-S001-0-6',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:21:00'), NULL, NULL, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:21:00'));
SET @o6 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 1, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:21:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '麻婆豆腐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o6;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 26.00, 1, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:21:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '回锅肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o6;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 4.00, 1, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:21:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o6;

-- #7 S001 D-1 A01 status=3 total=70.00 pay=65.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0001'), @s1, @t_a01, 'A01', 1, 3, 3,
  70.00, 5.00, 65.00, '', 'demo-S001-1-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:06:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00'));
SET @o7 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '宫保鸡丁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '特辣' AND k.`deleted` = 0
WHERE o.`id` = @o7;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 38.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '水煮牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o7;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 3, 6.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o7;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o7;

-- #8 S001 D-1 A06 status=3 total=134.00 pay=120.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0002'), @s1, @t_a06, 'A06', 2, 3, 6,
  134.00, 14.00, 120.00, '家庭聚餐', 'demo-S001-1-2',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:42:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00'));
SET @o8 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 22.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '干锅花菜' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o8;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 18.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '口水鸡' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o8;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '宫保鸡丁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '中辣' AND k.`deleted` = 0
WHERE o.`id` = @o8;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 36.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '扬州炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '大份' AND k.`deleted` = 0
WHERE o.`id` = @o8;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '鲜榨橙汁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o8;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 10.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '番茄蛋汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o8;

-- #9 S001 D-1 A05 status=3 total=34.00 pay=34.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0003'), @s1, @t_a05, 'A05', 1, 3, 2,
  34.00, 0.00, 34.00, '', 'demo-S001-1-3',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:31:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:42:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00'));
SET @o9 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '麻婆豆腐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o9;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 10.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '凉拌木耳' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o9;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 4.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o9;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 6.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o9;

-- #10 S001 D-2 A02 status=5 total=54.00 pay=54.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '%Y%m%d'), '0001'), @s1, @t_a02, 'A02', 1, 5, 2,
  54.00, 0.00, 54.00, '', 'demo-S001-2-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:21:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:40:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00'));
SET @o10 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 38.00, 3, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '水煮牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o10;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 4.00, 3, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o10;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 12.00, 3, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o10;

-- #11 S001 D-2 A03 status=3 total=76.00 pay=76.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '%Y%m%d'), '0002'), @s1, @t_a03, 'A03', 1, 3, 4,
  76.00, 0.00, 76.00, '', 'demo-S001-2-2',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:12:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00'));
SET @o11 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 18.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '口水鸡' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o11;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 26.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '回锅肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o11;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o11;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '柠檬可乐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o11;

-- #12 S001 D-3 A01 status=3 total=80.00 pay=70.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '%Y%m%d'), '0001'), @s1, @t_a01, 'A01', 1, 3, 4,
  80.00, 10.00, 70.00, '', 'demo-S001-3-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:22:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00'));
SET @o12 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '宫保鸡丁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '微辣' AND k.`deleted` = 0
WHERE o.`id` = @o12;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '麻婆豆腐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o12;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 22.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '干锅花菜' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o12;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o12;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '12:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o12;

-- #13 S001 D-4 A06 status=3 total=146.00 pay=140.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '%Y%m%d'), '0001'), @s1, @t_a06, 'A06', 2, 3, 6,
  146.00, 6.00, 140.00, '生日聚餐', 'demo-S001-4-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:52:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00'));
SET @o13 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 38.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '水煮牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o13;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 26.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '回锅肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o13;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 36.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '扬州炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '大份' AND k.`deleted` = 0
WHERE o.`id` = @o13;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 3, 36.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '鲜榨橙汁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o13;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 10.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '18:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '番茄蛋汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o13;

-- #14 S001 D-5 A02 status=3 total=26.00 pay=26.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '%Y%m%d'), '0001'), @s1, @t_a02, 'A02', 1, 3, 2,
  26.00, 0.00, 26.00, '', 'demo-S001-5-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:01:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:12:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00'));
SET @o14 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '葱油拌面' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o14;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '凉拌黄瓜' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o14;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 6.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o14;

-- #15 S001 D-6 A06 status=3 total=78.00 pay=78.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S001', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '%Y%m%d'), '0001'), @s1, @t_a06, 'A06', 1, 3, 4,
  78.00, 0.00, 78.00, '', 'demo-S001-6-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:12:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00'));
SET @o15 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '宫保鸡丁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '特辣' AND k.`deleted` = 0
WHERE o.`id` = @o15;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 18.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '扬州炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '大份' AND k.`deleted` = 0
WHERE o.`id` = @o15;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 14.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '麻婆豆腐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o15;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '米饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o15;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '柠檬可乐' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '默认' AND k.`deleted` = 0
WHERE o.`id` = @o15;

-- #16 S002 D-0 B01 status=3 total=90.00 pay=90.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0001'), @s2, @t_b01, 'B01', 1, 3, 2,
  90.00, 0.00, 90.00, '', 'demo-S002-0-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:52:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:15:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00'));
SET @o16 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 58.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '香辣烤鱼' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o16;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o16;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 20.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '11:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '鲜榨西瓜汁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o16;

-- #17 S002 D-0 B04 status=0 total=40.00 pay=40.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '0002'), @s2, @t_b04, 'B04', 1, 0, 2,
  40.00, 0.00, 40.00, '不要香菜', 'demo-S002-0-2',
  NULL, NULL, NULL, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00'));
SET @o17 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 28.00, 0, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '黑椒牛柳' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o17;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 0, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:25:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o17;

-- #18 S002 D-1 B03 status=3 total=50.00 pay=50.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0001'), @s2, @t_b03, 'B03', 1, 3, 2,
  50.00, 0.00, 50.00, '', 'demo-S002-1-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:12:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00'));
SET @o18 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 32.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蒜香排骨' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o18;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 10.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '阳春面' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o18;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 8.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '柠檬红茶' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o18;

-- #19 S002 D-1 B02 status=3 total=146.00 pay=140.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0002'), @s2, @t_b02, 'B02', 1, 3, 4,
  146.00, 6.00, 140.00, '朋友聚餐', 'demo-S002-1-2',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:32:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00'));
SET @o19 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 42.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '小炒黄牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o19;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 48.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '干锅虾' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o19;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o19;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 4, 32.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '18:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '柠檬红茶' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o19;

-- #20 S002 D-2 B01 status=3 total=46.00 pay=46.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '%Y%m%d'), '0001'), @s2, @t_b01, 'B01', 1, 3, 2,
  46.00, 0.00, 46.00, '', 'demo-S002-2-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:01:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:18:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00'));
SET @o20 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 28.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '黑椒牛柳' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o20;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o20;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 6.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o20;

-- #21 S002 D-3 B02 status=3 total=128.00 pay=128.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '%Y%m%d'), '0001'), @s2, @t_b02, 'B02', 1, 3, 4,
  128.00, 0.00, 128.00, '', 'demo-S002-3-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:02:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00'));
SET @o21 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 32.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蒜香排骨' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o21;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 42.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '小炒黄牛肉' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o21;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 2, 24.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o21;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 3, 30.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '鲜榨西瓜汁' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o21;

-- #22 S002 D-4 B03 status=3 total=66.00 pay=66.00
INSERT INTO `biz_order` (`order_no`, `store_id`, `table_id`, `table_no`, `source`, `status`, `guest_count`,
  `total_amount`, `discount_amount`, `pay_amount`, `remark`, `idempotent_key`,
  `accepted_at`, `ready_at`, `settled_at`, `created_at`, `updated_at`)
VALUES (CONCAT('S002', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '%Y%m%d'), '0001'), @s2, @t_b03, 'B03', 1, 3, 2,
  66.00, 0.00, 66.00, '', 'demo-S002-4-1',
  TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:31:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00'));
SET @o22 = LAST_INSERT_ID();
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 48.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '干锅虾' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o22;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 12.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '蛋炒饭' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o22;
INSERT INTO `order_item` (`store_id`, `order_id`, `order_no`, `dish_id`, `dish_name`, `sku_id`, `sku_name`, `price`, `quantity`, `amount`, `status`, `remark`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, d.`id`, d.`dish_name`, k.`id`, k.`sku_name`, d.`price` + k.`price_extra`, 1, 6.00, 2, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00')
FROM `biz_order` o
JOIN `dish` d ON d.`store_id` = o.`store_id` AND d.`dish_name` = '酸梅汤' AND d.`deleted` = 0
JOIN `dish_sku` k ON k.`dish_id` = d.`id` AND k.`sku_name` = '标准' AND k.`deleted` = 0
WHERE o.`id` = @o22;

-- ---------------------------------------------------------------------------
-- 6. 支付记录（已结账/已退款订单为已支付；A05 已出餐待结账为待支付；已取消无支付单）
-- ---------------------------------------------------------------------------
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:42:00')
FROM `biz_order` o WHERE o.`id` = @o1;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:25:00')
FROM `biz_order` o WHERE o.`id` = @o2;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 0, 0, NULL, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:05:00')
FROM `biz_order` o WHERE o.`id` = @o4;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 3, o.`pay_amount`, 1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:26:00')
FROM `biz_order` o WHERE o.`id` = @o5;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:55:00')
FROM `biz_order` o WHERE o.`id` = @o7;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:38:00')
FROM `biz_order` o WHERE o.`id` = @o8;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 3, o.`pay_amount`, 1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:55:00')
FROM `biz_order` o WHERE o.`id` = @o9;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '11:58:00')
FROM `biz_order` o WHERE o.`id` = @o10;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:50:00')
FROM `biz_order` o WHERE o.`id` = @o11;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:05:00')
FROM `biz_order` o WHERE o.`id` = @o12;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '19:45:00')
FROM `biz_order` o WHERE o.`id` = @o13;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 3, o.`pay_amount`, 1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '12:30:00')
FROM `biz_order` o WHERE o.`id` = @o14;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '19:50:00')
FROM `biz_order` o WHERE o.`id` = @o15;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00')
FROM `biz_order` o WHERE o.`id` = @o16;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '12:45:00')
FROM `biz_order` o WHERE o.`id` = @o18;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 2, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:20:00')
FROM `biz_order` o WHERE o.`id` = @o19;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 3, o.`pay_amount`, 1, @u_cashier2, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:35:00')
FROM `biz_order` o WHERE o.`id` = @o20;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 1, o.`pay_amount`, 1, 0, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '19:55:00')
FROM `biz_order` o WHERE o.`id` = @o21;
INSERT INTO `payment_record` (`pay_no`, `store_id`, `order_id`, `order_no`, `method`, `amount`, `status`, `operator_id`, `paid_at`, `created_at`, `updated_at`)
SELECT CONCAT('PAY', o.`order_no`), o.`store_id`, o.`id`, o.`order_no`, 3, o.`pay_amount`, 1, @u_cashier2, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '13:05:00')
FROM `biz_order` o WHERE o.`id` = @o22;

-- ---------------------------------------------------------------------------
-- 7. 订单评价（12 条：S001 9 条 / S002 3 条，均为已结账订单）
-- ---------------------------------------------------------------------------
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '菜品很香，上菜很快，服务热情，下次还来！', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '10:50:00')
FROM `biz_order` o WHERE o.`id` = @o1;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 4, '分量足，味道不错，稍微有点咸。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:35:00')
FROM `biz_order` o WHERE o.`id` = @o2;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '特辣很过瘾，牛肉很嫩。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '13:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '13:05:00')
FROM `biz_order` o WHERE o.`id` = @o7;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 4, '适合聚餐，上菜速度还可以。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:50:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:50:00')
FROM `biz_order` o WHERE o.`id` = @o8;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 4, '口味不错，性价比高。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '13:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '13:00:00')
FROM `biz_order` o WHERE o.`id` = @o11;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 3, '上菜有点慢，味道还可以。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:20:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '13:20:00')
FROM `biz_order` o WHERE o.`id` = @o12;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '家庭聚餐很满意，推荐水煮牛肉。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '20:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 4 DAY), '20:00:00')
FROM `biz_order` o WHERE o.`id` = @o13;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '味道很地道，孩子也爱吃。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '20:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 6 DAY), '20:05:00')
FROM `biz_order` o WHERE o.`id` = @o15;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '烤鱼很入味，分量足。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '12:45:00')
FROM `biz_order` o WHERE o.`id` = @o16;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 4, '排骨很香，出餐稍慢。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '13:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '13:00:00')
FROM `biz_order` o WHERE o.`id` = @o18;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 4, '牛肉很嫩，干锅虾很入味。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:35:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '19:35:00')
FROM `biz_order` o WHERE o.`id` = @o19;
INSERT INTO `order_review` (`store_id`, `order_id`, `order_no`, `table_id`, `table_no`, `rating`, `content`, `created_at`, `updated_at`)
SELECT o.`store_id`, o.`id`, o.`order_no`, o.`table_id`, o.`table_no`, 5, '菜品精致，环境也很好，值得再来。', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '20:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '20:10:00')
FROM `biz_order` o WHERE o.`id` = @o21;

-- ---------------------------------------------------------------------------
-- 8. 退款记录：整单退款 1 笔（已通过，订单 5 已退款 + 明细 3 已退），单品退款 1 笔（待审核）
-- ---------------------------------------------------------------------------
-- 退款 1：昨天 A05 订单单品退款（待审核），退「凉拌木耳」10.00 元，订单保持已结账
INSERT INTO `refund_record` (`refund_no`, `store_id`, `order_id`, `order_no`, `payment_id`, `refund_type`, `amount`, `reason`, `audit_status`, `apply_user_id`, `audit_user_id`, `audit_at`, `audit_remark`, `created_at`, `updated_at`)
SELECT CONCAT('RFD', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '0001'), o.`store_id`, o.`id`, o.`order_no`, p.`id`, 2, 10.00, '凉拌木耳口味偏咸，顾客申请退单品', 0, @u_cashier1, 0, NULL, '', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:05:00')
FROM `biz_order` o JOIN `payment_record` p ON p.`order_id` = o.`id` WHERE o.`id` = @o9;
SET @rfd1 = LAST_INSERT_ID();
INSERT INTO `refund_item` (`refund_id`, `order_item_id`, `store_id`, `amount`, `created_at`, `updated_at`)
SELECT @rfd1, oi.`id`, oi.`store_id`, 10.00, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:05:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:05:00')
FROM `order_item` oi WHERE oi.`order_id` = @o9 AND oi.`dish_name` = '凉拌木耳' AND oi.`deleted` = 0;

-- 退款 2：前天 A02 订单整单退款（已通过），订单状态 5 + 明细全部已退
INSERT INTO `refund_record` (`refund_no`, `store_id`, `order_id`, `order_no`, `payment_id`, `refund_type`, `amount`, `reason`, `audit_status`, `apply_user_id`, `audit_user_id`, `audit_at`, `audit_remark`, `created_at`, `updated_at`)
SELECT CONCAT('RFD', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '%Y%m%d'), '0001'), o.`store_id`, o.`id`, o.`order_no`, p.`id`, 1, o.`pay_amount`, '顾客反馈上错菜，协商整单退款', 1, @u_cashier1, @u_manager1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:30:00'), '同意整单退款', TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:10:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:30:00')
FROM `biz_order` o JOIN `payment_record` p ON p.`order_id` = o.`id` WHERE o.`id` = @o10;
SET @rfd2 = LAST_INSERT_ID();
INSERT INTO `refund_item` (`refund_id`, `order_item_id`, `store_id`, `amount`, `created_at`, `updated_at`)
SELECT @rfd2, oi.`id`, oi.`store_id`, oi.`amount`, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:30:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '12:30:00')
FROM `order_item` oi WHERE oi.`order_id` = @o10 AND oi.`deleted` = 0;

-- ---------------------------------------------------------------------------
-- 9. 已交班记录（仅历史已交班，不占用"开班"状态；金额按交班窗口实时口径回填）
-- ---------------------------------------------------------------------------
INSERT INTO `shift_record` (`shift_no`, `store_id`, `cashier_id`, `start_time`, `end_time`, `cash_amount`, `online_amount`, `refund_amount`, `discount_amount`, `order_count`, `status`, `created_at`, `updated_at`)
VALUES (CONCAT('SF', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '%Y%m%d'), '01'), @s1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:30:00'), 0.00, 0.00, 0.00, 0.00, 0, 1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 0 DAY), '13:30:00'));
INSERT INTO `shift_record` (`shift_no`, `store_id`, `cashier_id`, `start_time`, `end_time`, `cash_amount`, `online_amount`, `refund_amount`, `discount_amount`, `order_count`, `status`, `created_at`, `updated_at`)
VALUES (CONCAT('SF', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '01'), @s1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:30:00'), 0.00, 0.00, 0.00, 0.00, 0, 1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:30:00'));
INSERT INTO `shift_record` (`shift_no`, `store_id`, `cashier_id`, `start_time`, `end_time`, `cash_amount`, `online_amount`, `refund_amount`, `discount_amount`, `order_count`, `status`, `created_at`, `updated_at`)
VALUES (CONCAT('SF', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '%Y%m%d'), '01'), @s1, @u_cashier1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '20:00:00'), 0.00, 0.00, 0.00, 0.00, 0, 1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 2 DAY), '20:00:00'));
INSERT INTO `shift_record` (`shift_no`, `store_id`, `cashier_id`, `start_time`, `end_time`, `cash_amount`, `online_amount`, `refund_amount`, `discount_amount`, `order_count`, `status`, `created_at`, `updated_at`)
VALUES (CONCAT('SF', DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y%m%d'), '02'), @s2, @u_cashier2, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:30:00'), 0.00, 0.00, 0.00, 0.00, 0, 1, TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '09:00:00'), TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '20:30:00'));

-- 按交班窗口回填班次汇总（与 PosShiftService.summarize 同口径：已支付按 paid_at、已通过退款按 audit_at、优惠按 settled_at）
UPDATE `shift_record` s SET
  s.`cash_amount` = COALESCE((SELECT SUM(p.`amount`) FROM `payment_record` p WHERE p.`store_id` = s.`store_id` AND p.`status` = 1 AND p.`method` = 3 AND p.`deleted` = 0 AND p.`paid_at` >= s.`start_time` AND p.`paid_at` <= s.`end_time`), 0.00),
  s.`online_amount` = COALESCE((SELECT SUM(p.`amount`) FROM `payment_record` p WHERE p.`store_id` = s.`store_id` AND p.`status` = 1 AND p.`method` <> 3 AND p.`deleted` = 0 AND p.`paid_at` >= s.`start_time` AND p.`paid_at` <= s.`end_time`), 0.00),
  s.`refund_amount` = COALESCE((SELECT SUM(r.`amount`) FROM `refund_record` r WHERE r.`store_id` = s.`store_id` AND r.`audit_status` = 1 AND r.`deleted` = 0 AND r.`audit_at` >= s.`start_time` AND r.`audit_at` <= s.`end_time`), 0.00),
  s.`discount_amount` = COALESCE((SELECT SUM(o.`discount_amount`) FROM `biz_order` o WHERE o.`store_id` = s.`store_id` AND o.`deleted` = 0 AND o.`settled_at` >= s.`start_time` AND o.`settled_at` <= s.`end_time`), 0.00),
  s.`order_count` = (SELECT COUNT(DISTINCT p.`order_id`) FROM `payment_record` p WHERE p.`store_id` = s.`store_id` AND p.`status` = 1 AND p.`deleted` = 0 AND p.`paid_at` >= s.`start_time` AND p.`paid_at` <= s.`end_time`)
WHERE s.`shift_no` LIKE 'SF%';

