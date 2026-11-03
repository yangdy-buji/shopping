-- 切片 P（变更 iteration-4 #361、#364）：支付与退款查看 payment:read、退款重试与线下退款 payment:refund:manage、渠道对账 payment:reconcile
-- 授给预置角色财务（id 5）；管理员为 "*"。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:read'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:read"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:refund:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:refund:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'payment:reconcile'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"payment:reconcile"') AND NOT JSON_CONTAINS(permissions, '"*"');
