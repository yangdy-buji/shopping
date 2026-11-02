-- 迭代 4 拒付权限点授给预置角色财务（id 5）：payment:dispute（拒付列表、详情、跟进、证据暂存与提交）、payment:dispute:accept（接受拒付发起与复核，敏感，双人）。
-- 管理员为 "*"。只追加不存在的权限点，运营在后台改过的角色不受影响（变更 iteration-4 #42）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:dispute'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:dispute"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:dispute:accept'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:dispute:accept"') AND NOT JSON_CONTAINS(permissions, '"*"');
