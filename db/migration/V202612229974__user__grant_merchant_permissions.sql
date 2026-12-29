-- 归属：user（admin_role）。商家管理权限（变更 iteration-5 #1065）：自营运营邀请与停用商家，合规审核资质；管理员为 "*"。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'merchant:manage'), updated_at = UTC_TIMESTAMP(3)
 WHERE preset = 1 AND id = 2 AND NOT JSON_CONTAINS(permissions, '"merchant:manage"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'merchant:review'), updated_at = UTC_TIMESTAMP(3)
 WHERE preset = 1 AND id = 6 AND NOT JSON_CONTAINS(permissions, '"merchant:review"') AND NOT JSON_CONTAINS(permissions, '"*"');
