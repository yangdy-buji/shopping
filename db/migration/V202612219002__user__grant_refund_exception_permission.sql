-- 退款异常待办权限点 payment:refund:exception 授给预置角色财务（id 5）；管理员为 "*"。
-- 只追加不存在的权限点，运营在后台改过的角色不受影响（变更 iteration-4 #185）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:refund:exception'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:refund:exception"') AND NOT JSON_CONTAINS(permissions, '"*"');
