-- 归属：user（admin_role）。B2B 贸易站步 2–3（设计 22-B2B 贸易站 §5.3、§6）：新权限点 b2b:opportunity（商机，自己负责的与未分派的）、
-- b2b:opportunity-lead（全部商机与分派，敏感）、b2b:contact（联系方式明文，敏感）、chat:agent（聊天坐席）、chat:manage（聊天管理，敏感）。
-- B2B 业务员（id 32）追加 opportunity、contact、chat:agent；B2B 主管（id 33）追加全部五个。只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:opportunity'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 32 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:opportunity"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:contact'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 32 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:contact"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'chat:agent'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 32 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"chat:agent"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:opportunity'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:opportunity"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:opportunity-lead'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:opportunity-lead"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'b2b:contact'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"b2b:contact"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'chat:agent'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"chat:agent"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'chat:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 33 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"chat:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
