-- 归属：user（admin_role）。切片 U2：搜索运营授予预置“自营运营”角色（id 2）（变更 iteration-5 #236）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'search:ops'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"search:ops"') AND NOT JSON_CONTAINS(permissions, '"*"');
