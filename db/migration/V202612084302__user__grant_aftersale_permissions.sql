-- 迭代 3 切片 3 售后权限授给预置角色（变更 iteration-3 #33 协调人决定“各切片补授权迁移”）：
--   自营运营：售后队列 aftersale:handle、到仓验收 aftersale:inspect；仓库：到仓验收 aftersale:inspect；客服已含 aftersale:handle。
--   强制退款 aftersale:force_refund（敏感）只给管理员（"*"）。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'aftersale:handle'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"aftersale:handle"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'aftersale:inspect'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"aftersale:inspect"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'aftersale:inspect'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"aftersale:inspect"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'aftersale:handle'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 4 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"aftersale:handle"') AND NOT JSON_CONTAINS(permissions, '"*"');
