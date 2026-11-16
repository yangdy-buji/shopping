-- 归属：user（admin_account）。只加列与索引，前向兼容。
-- 员工身份接入 Passport（变更 5-#785，规格 §7.3）：admin_account 作为 Passport 成员的本地影子，按 idp_subject（Passport sub）查找。
-- 应急账号标记：PASSPORT 模式下只有 break_glass = 1 的账号可在开关开启时本地登录（计划 Task 8）。
ALTER TABLE admin_account ADD COLUMN break_glass TINYINT(1) NOT NULL DEFAULT 0 COMMENT '应急账号（PASSPORT 模式下可本地登录）';
-- MySQL 的唯一索引允许多个 NULL：未关联 Passport 的本地账号不受影响。
CREATE UNIQUE INDEX uk_admin_account_idp_subject ON admin_account (idp_subject);
