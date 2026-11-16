-- 归属：user（admin_account、staff_reconcile_state）。只加可空列、清对账游标，前向兼容。
-- 员工身份接入 Passport（变更 5-#785，规格 §12 第 4 条）：事件推送关闭时对账也要让角色变更生效。记下上次同步的 Passport 成员
-- “角色键（排序去重）+ 映射后的状态”的 SHA-256 指纹；对账取回的成员指纹变了即删会话，只是 updatedAt 变（如外部 ID 回写）不删。
-- 为空 = 还没有基线：第一次看到时只记基线、不删会话（登录时按 ID Token 的 authz.roles 记基线）。
ALTER TABLE admin_account ADD COLUMN passport_access_fp CHAR(64) NULL COMMENT 'Passport 成员角色与状态指纹（对账判定角色变更）';
-- 清掉对账游标，下一轮全量拉取一次，给已有影子账号记上基线（否则长期未变更的成员要到第一次真变更才有基线、那次变更会漏掉）。
-- 切换时间（job = user.staff-import.cutover）不动。
DELETE FROM staff_reconcile_state WHERE job = 'user.staff-reconcile';
