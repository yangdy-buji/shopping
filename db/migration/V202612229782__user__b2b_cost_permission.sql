-- 归属：user（admin_role）。化妆品规格表导入（b2b-#44）：新权限点 b2b:cost（查看与修改底价，敏感），预置给「B2B 主管」（id 33）。
-- 只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:cost'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:cost"') AND NOT JSON_CONTAINS(permissions, '"*"');
