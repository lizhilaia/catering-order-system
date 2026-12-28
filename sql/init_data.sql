-- ============================================================================
-- 连锁餐饮点单系统 · 演示数据
-- 前置：先执行 sql/schema.sql
-- 重跑：单次导入即可；需重复演练时先执行 sql/reset_dev.sql（会清空数据）
-- 内容：2 门店 / 3 桌台 / 5 分类 / 8 菜品 / 11 规格 / 3 角色 / 4 账号
-- 菜品演示要点（I-04）：
--   S001 一号店：多规格（微辣/中辣/特辣）+ 库存 0 售罄样例 + 已下架样例 + 双规格主食
--   S002 二号店：独立菜单，菜品名与 S001 完全不同，用于验证「A 店桌码只显示 A 店菜品」
-- 演示口令（仅开发环境）：
--   admin     / Admin@123     总部管理员（HQ_ADMIN，store_id=0）
--   manager01 / Store@123     一号店店长（MANAGER，S001）
--   cashier01 / Cashier@123   一号店收银员（CASHIER，S001）
--   manager_off / Store@123   一号店店长·停用样例（status=0，口令正确也返回 4005）
-- 隔离验证：S002 二号店（演示隔离店）仅用于验证店长跨店 403，不配置账号。
-- ============================================================================

USE `catering_order_dev`;

-- ---------------------------------------------------------------------------
-- 角色
-- ---------------------------------------------------------------------------
INSERT INTO `sys_role` (`role_code`, `role_name`, `permission`, `status`, `store_id`)
VALUES ('HQ_ADMIN', '总部管理员', 'admin:*', 1, 0),
       ('MANAGER', '店长', 'store:view,table:manage,dish:view,dish:manage,order:view,kds:view,refund:audit,report:view,review:view,member:view,member:manage', 1, 0),
       ('CASHIER', '收银员', 'table:open,order:create,order:settle,order:view,refund:apply,dish:view', 1, 0)
ON DUPLICATE KEY UPDATE `role_name` = VALUES(`role_name`),
                        `permission` = VALUES(`permission`);

-- ---------------------------------------------------------------------------
-- 门店（store_id 回填为本店主键）
--   S001 一号店：演示主门店，含全部演示账号
--   S002 二号店：仅供隔离验证，不配置账号，桌号用 B 前缀避免与 S001 混淆
-- ---------------------------------------------------------------------------
INSERT INTO `store` (`store_code`, `store_name`, `address`, `phone`, `business_status`, `store_id`)
VALUES ('S001', '一号店（演示店）', '示例市示例区示例路 1 号', '0551-00000001', 1, 0)
ON DUPLICATE KEY UPDATE `store_name` = VALUES(`store_name`),
                        `address` = VALUES(`address`),
                        `phone` = VALUES(`phone`);

INSERT INTO `store` (`store_code`, `store_name`, `address`, `phone`, `business_status`, `store_id`)
VALUES ('S002', '二号店（隔离验证店）', '示例市示例区示例路 99 号', '0551-00000002', 1, 0)
ON DUPLICATE KEY UPDATE `store_name` = VALUES(`store_name`),
                        `address` = VALUES(`address`),
                        `phone` = VALUES(`phone`);

UPDATE `store` SET `store_id` = `id` WHERE `store_code` IN ('S001', 'S002');

-- ---------------------------------------------------------------------------
-- 员工账号（口令为 BCrypt 哈希）
-- ---------------------------------------------------------------------------
INSERT INTO `sys_user` (`username`, `password`, `real_name`, `phone`, `role_code`, `store_id`, `status`)
SELECT 'admin', '$2a$10$xCvYdRDxyiy/w3oRYBf.5utN7Qb7TYNk5K2lWIxSvpVqSpU3Aex6e',
       '总部管理员', '13800000001', 'HQ_ADMIN', 0, 1
ON DUPLICATE KEY UPDATE `real_name` = VALUES(`real_name`);

INSERT INTO `sys_user` (`username`, `password`, `real_name`, `phone`, `role_code`, `store_id`, `status`)
SELECT 'manager01', '$2a$10$X3y2ZBBGdHgu6xV775UiHe3v/Nv63OIGmmgkGpTiWAp8I0SQolM56',
       '张店长', '13800000002', 'MANAGER', s.`id`, 1
FROM `store` s WHERE s.`store_code` = 'S001'
ON DUPLICATE KEY UPDATE `real_name` = VALUES(`real_name`), `store_id` = VALUES(`store_id`);

INSERT INTO `sys_user` (`username`, `password`, `real_name`, `phone`, `role_code`, `store_id`, `status`)
SELECT 'cashier01', '$2a$10$sCLgrKZv/vIup.r8a5/g1.NjxF5Jm4DtjkshzVxijJ96Oy61PofSG',
       '李收银', '13800000003', 'CASHIER', s.`id`, 1
FROM `store` s WHERE s.`store_code` = 'S001'
ON DUPLICATE KEY UPDATE `real_name` = VALUES(`real_name`), `store_id` = VALUES(`store_id`);

-- 停用账号样例：口令正确也返回 4005，用于验收"停用账号不返回 500"
INSERT INTO `sys_user` (`username`, `password`, `real_name`, `phone`, `role_code`, `store_id`, `status`)
SELECT 'manager_off', '$2a$10$X3y2ZBBGdHgu6xV775UiHe3v/Nv63OIGmmgkGpTiWAp8I0SQolM56',
       '王停用', '13800000004', 'MANAGER', s.`id`, 0
FROM `store` s WHERE s.`store_code` = 'S001'
ON DUPLICATE KEY UPDATE `real_name` = VALUES(`real_name`), `store_id` = VALUES(`store_id`),
                        `status` = VALUES(`status`);

-- ---------------------------------------------------------------------------
-- 桌台
--   二维码内容由接口按 storeId + tableId + HMAC 签名实时生成，库里不存签名。
-- ---------------------------------------------------------------------------
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT s.`id`, 'A01', '大厅', 0, 4
FROM `store` s WHERE s.`store_code` = 'S001'
ON DUPLICATE KEY UPDATE `area` = VALUES(`area`);

INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT s.`id`, 'A02', '大厅', 0, 6
FROM `store` s WHERE s.`store_code` = 'S001'
ON DUPLICATE KEY UPDATE `area` = VALUES(`area`);

-- S002 桌台：B 前缀桌号，与 S001 的 A 前缀不重复，便于日志与截图区分
INSERT INTO `dining_table` (`store_id`, `table_no`, `area`, `status`, `seats`)
SELECT s.`id`, 'B01', '大厅', 0, 4
FROM `store` s WHERE s.`store_code` = 'S002'
ON DUPLICATE KEY UPDATE `area` = VALUES(`area`);

-- ---------------------------------------------------------------------------
-- 菜品分类
--   dish_category 无唯一键，ON DUPLICATE KEY 不会生效，故用 NOT EXISTS 保证可重复导入
--   S001：热菜 / 凉菜 / 主食
--   S002：二号店·招牌 / 二号店·饮品（与 S001 命名明显不同，便于肉眼判断门店隔离）
-- ---------------------------------------------------------------------------
INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT s.`id`, v.`name`, v.`sort_no`, 1
FROM `store` s
JOIN (SELECT '热菜' AS `name`, 1 AS `sort_no`
      UNION ALL SELECT '凉菜', 2
      UNION ALL SELECT '主食', 3) v
WHERE s.`store_code` = 'S001'
  AND NOT EXISTS (SELECT 1 FROM `dish_category` c
                  WHERE c.`store_id` = s.`id` AND c.`category_name` = v.`name` AND c.`deleted` = 0);

INSERT INTO `dish_category` (`store_id`, `category_name`, `sort_no`, `status`)
SELECT s.`id`, v.`name`, v.`sort_no`, 1
FROM `store` s
JOIN (SELECT '二号店·招牌' AS `name`, 1 AS `sort_no`
      UNION ALL SELECT '二号店·饮品', 2) v
WHERE s.`store_code` = 'S002'
  AND NOT EXISTS (SELECT 1 FROM `dish_category` c
                  WHERE c.`store_id` = s.`id` AND c.`category_name` = v.`name` AND c.`deleted` = 0);

-- ---------------------------------------------------------------------------
-- 菜品
--   S001：
--     宫保鸡丁  热菜  12.00  多规格（微辣/中辣/特辣，特辣加价 2.00）
--     鱼香肉丝  热菜  10.00  单规格「默认」，库存 0（验证 soldOut）
--     凉拌黄瓜  凉菜   8.00  单规格「默认」，库存充足
--     扬州炒饭  主食  15.00  双规格（小份 +0 / 大份 +3），验证"起价"
--     糖醋里脊  热菜  18.00  单规格，status=0 已下架（验证下架不可见）
--   S002：
--     黑椒牛柳  二号店·招牌  28.00
--     蒜香排骨  二号店·招牌  32.00
--     酸梅汤    二号店·饮品   6.00
-- ---------------------------------------------------------------------------
INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT s.`id`, c.`id`, v.`dish_name`, v.`price`, v.`unit`, v.`description`, v.`status`, v.`sort_no`
FROM `store` s
JOIN `dish_category` c ON c.`store_id` = s.`id` AND c.`deleted` = 0
JOIN (SELECT '热菜' AS `category_name`, '宫保鸡丁' AS `dish_name`, 12.00 AS `price`, '份' AS `unit`,
             '经典川菜，可选辣度' AS `description`, 1 AS `status`, 1 AS `sort_no`
      UNION ALL SELECT '热菜', '鱼香肉丝', 10.00, '份', '甜酸微辣（库存为 0，用于验证售罄标记）', 1, 2
      UNION ALL SELECT '凉菜', '凉拌黄瓜', 8.00, '份', '爽口开胃小菜', 1, 1
      UNION ALL SELECT '主食', '扬州炒饭', 15.00, '份', '可选小份/大份，大份加价 3 元', 1, 1
      UNION ALL SELECT '热菜', '糖醋里脊', 18.00, '份', '已下架样例，后台可见、列表不出现', 0, 3) v
  ON c.`category_name` = v.`category_name`
WHERE s.`store_code` = 'S001'
  AND NOT EXISTS (SELECT 1 FROM `dish` d
                  WHERE d.`store_id` = s.`id` AND d.`dish_name` = v.`dish_name` AND d.`deleted` = 0);

INSERT INTO `dish` (`store_id`, `category_id`, `dish_name`, `price`, `unit`, `description`, `status`, `sort_no`)
SELECT s.`id`, c.`id`, v.`dish_name`, v.`price`, v.`unit`, v.`description`, v.`status`, v.`sort_no`
FROM `store` s
JOIN `dish_category` c ON c.`store_id` = s.`id` AND c.`deleted` = 0
JOIN (SELECT '二号店·招牌' AS `category_name`, '黑椒牛柳' AS `dish_name`, 28.00 AS `price`, '份' AS `unit`,
             '二号店招牌菜' AS `description`, 1 AS `status`, 1 AS `sort_no`
      UNION ALL SELECT '二号店·招牌', '蒜香排骨', 32.00, '份', '二号店招牌菜', 1, 2
      UNION ALL SELECT '二号店·饮品', '酸梅汤', 6.00, '杯', '冰镇酸梅汤', 1, 1) v
  ON c.`category_name` = v.`category_name`
WHERE s.`store_code` = 'S002'
  AND NOT EXISTS (SELECT 1 FROM `dish` d
                  WHERE d.`store_id` = s.`id` AND d.`dish_name` = v.`dish_name` AND d.`deleted` = 0);

-- ---------------------------------------------------------------------------
-- 菜品规格
--   每个菜品至少一条；单规格统一命名「默认」或「标准」，加价 0.00
-- ---------------------------------------------------------------------------
INSERT INTO `dish_sku` (`store_id`, `dish_id`, `sku_name`, `price_extra`, `stock`, `status`, `sort_no`)
SELECT s.`id`, d.`id`, v.`sku_name`, v.`price_extra`, v.`stock`, 1, v.`sort_no`
FROM `store` s
JOIN `dish` d ON d.`store_id` = s.`id` AND d.`deleted` = 0
JOIN (SELECT '宫保鸡丁' AS `dish_name`, '微辣' AS `sku_name`, 0.00 AS `price_extra`, 50 AS `stock`, 1 AS `sort_no`
      UNION ALL SELECT '宫保鸡丁', '中辣', 0.00, 50, 2
      UNION ALL SELECT '宫保鸡丁', '特辣', 2.00, 50, 3
      UNION ALL SELECT '鱼香肉丝', '默认', 0.00, 0, 1
      UNION ALL SELECT '凉拌黄瓜', '默认', 0.00, 80, 1
      UNION ALL SELECT '扬州炒饭', '小份', 0.00, 40, 1
      UNION ALL SELECT '扬州炒饭', '大份', 3.00, 30, 2
      UNION ALL SELECT '糖醋里脊', '默认', 0.00, 20, 1
      UNION ALL SELECT '黑椒牛柳', '标准', 0.00, 30, 1
      UNION ALL SELECT '蒜香排骨', '标准', 0.00, 25, 1
      UNION ALL SELECT '酸梅汤', '标准', 0.00, 100, 1) v
  ON d.`dish_name` = v.`dish_name`
WHERE s.`store_code` IN ('S001', 'S002')
  AND NOT EXISTS (SELECT 1 FROM `dish_sku` k
                  WHERE k.`dish_id` = d.`id` AND k.`sku_name` = v.`sku_name` AND k.`deleted` = 0);