-- 归属：user。PASSPORT 模式的员工权限快照（变更 5-#788，2026-11-28 staging 走查发现）：本地只存角色指纹，按“谁有某项权限”找员工的地方
-- （B2B 商机分派与转交、聊天坐席、客服队列成员、引流负责人、AI 日报收件人）读本地角色表，在 Passport 新建的员工找不到。
--   passport_permissions：最近一次经 Passport 登录时 ID Token 的 authz.permissions（JSON 数组）；NULL = 本功能上线后还没经 Passport 登录过
--     （迁移导入的人沿用本地角色）；'[]' = 角色已变、待重新登录（对账删会话后置空数组，不回落到冻结的本地角色）。
--   passport_permissions_at：写入时刻（UTC）。
ALTER TABLE admin_account
  ADD COLUMN passport_permissions    TEXT        NULL COMMENT 'PASSPORT 模式员工权限快照（ID Token authz.permissions，JSON 数组）' AFTER passport_access_fp,
  ADD COLUMN passport_permissions_at DATETIME(3) NULL COMMENT '权限快照写入时刻（UTC）' AFTER passport_permissions;
