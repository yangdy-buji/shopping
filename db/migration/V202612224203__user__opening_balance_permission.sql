-- 归属：user（admin_role；波次 1 遗留修复 W1F，变更 iteration-5 #183，处理 iteration-4 #409④）。期初库存录入改为独立敏感权限 inventory:opening-balance，
-- 只授给预置角色财务（id 5）；持有 inventory:adjust 的库存运营不再能录入。管理员为 "*"。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'inventory:opening-balance'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"inventory:opening-balance"') AND NOT JSON_CONTAINS(permissions, '"*"');
