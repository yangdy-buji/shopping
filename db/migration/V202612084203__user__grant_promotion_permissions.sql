-- 迭代 3 营销权限点授给预置角色（iteration-3 #33 协调人决定：各切片补授权迁移）：
--   自营运营：营销中心（promotion:manage）、发券（promotion:issue，敏感）。管理员为 "*"。
-- 只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'promotion:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"promotion:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'promotion:issue'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"promotion:issue"') AND NOT JSON_CONTAINS(permissions, '"*"');
