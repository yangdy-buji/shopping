-- 归属：user（admin_role）。商家结算管理权限（变更 iteration-5 #1064）授予预置角色财务；管理员为 "*"。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'settlement:seller'), updated_at = UTC_TIMESTAMP(3)
 WHERE preset = 1 AND id = 5 AND NOT JSON_CONTAINS(permissions, '"settlement:seller"') AND NOT JSON_CONTAINS(permissions, '"*"');
