-- ============================================================================
-- 连锁餐饮点单系统 · 开发库重置脚本
-- !!! 仅限开发库，会清空数据 !!!  禁止在任何含真实数据的库上执行。
-- 用法：在本目录（sql/）下执行，mysql -uroot -p < reset_dev.sql
--       SOURCE 为相对路径，依赖当前工作目录
-- 顺序：建库（若不存在）-> 清空全部表 -> 重新建表 -> 写入基础演示数据 -> 写入演示增强数据
-- 注意：本脚本只影响 catering_order_dev；catering_order_legacy 为只读归档库，切勿指向它。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS `catering_order_dev`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE `catering_order_dev`;

SET FOREIGN_KEY_CHECKS = 0;

DROP TABLE IF EXISTS `member_transaction`;
DROP TABLE IF EXISTS `member`;
DROP TABLE IF EXISTS `order_review`;
DROP TABLE IF EXISTS `operation_log`;
DROP TABLE IF EXISTS `shift_record`;
DROP TABLE IF EXISTS `refund_record`;
DROP TABLE IF EXISTS `refund_item`;
DROP TABLE IF EXISTS `payment_record`;
DROP TABLE IF EXISTS `order_item`;
DROP TABLE IF EXISTS `biz_order`;
DROP TABLE IF EXISTS `dish_sku`;
DROP TABLE IF EXISTS `dish`;
DROP TABLE IF EXISTS `dish_category`;
DROP TABLE IF EXISTS `dining_table`;
DROP TABLE IF EXISTS `sys_user`;
DROP TABLE IF EXISTS `store`;
DROP TABLE IF EXISTS `sys_role`;

SET FOREIGN_KEY_CHECKS = 1;

SOURCE schema.sql;
SOURCE init_data.sql;
SOURCE demo_data.sql;