-- 迭代 2 新增权限点授给预置角色（迭代 2 设计变更 #48、#73）：
--   自营运营：仓库与选仓规则；仓库：仓库与选仓规则、物流与发货设置。风控名单（risk:manage，敏感）只给管理员（"*"）。
-- 只追加不存在的权限点，运营在后台改过的角色不受影响（已含该权限点则不重复）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'inventory:warehouse'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"inventory:warehouse"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'inventory:warehouse'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"inventory:warehouse"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:setting'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:setting"') AND NOT JSON_CONTAINS(permissions, '"*"');
