-- 迭代 3 客服权限点授给预置角色（iteration-3 #33 协调人决定：各切片补授权迁移；变更 #126）：
--   客服（id 4）：赔付单（cs:compensation，发起赔付、第 1 级自批）；
--   财务（id 5）：客服工单只读外的赔付审批（cs:compensation:approve，敏感）与人工打款登记（cs:compensation:payout，敏感），并可查看赔付单（cs:compensation）。
--   管理员为 "*"。预置角色中没有 CS_LEAD / CS_MANAGER，组长、经理由管理员在后台新建角色并授 cs:compensation:approve。
-- 只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:compensation'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 4 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:compensation"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:compensation'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:compensation"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:compensation:approve'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:compensation:approve"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'cs:compensation:payout'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 5 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"cs:compensation:payout"') AND NOT JSON_CONTAINS(permissions, '"*"');
