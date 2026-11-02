-- 迭代 3 切片 4 新增权限点 trade:order:operate（运营关单、代取消、代完成、延后完成、代改地址；变更 iteration-3 #108）授给预置“客服”角色；
-- 管理员为 "*"。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'trade:order:operate'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 4 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"trade:order:operate"') AND NOT JSON_CONTAINS(permissions, '"*"');
