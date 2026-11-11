-- 买家封禁与解封（管理后台 #13，变更 iteration-5 #702，请用户确认授予范围）：新权限点 user:ban（敏感）授给预置角色“客服主管”（id 7）；
-- 管理员为 "*"。查看买家沿用 user:read（客服、客服主管已有）。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'user:ban'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 7 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"user:ban"') AND NOT JSON_CONTAINS(permissions, '"*"');
