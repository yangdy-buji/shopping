-- 迭代 3 切片 1（履约）权限授予预置角色（设计变更 iteration-3 #33 协调人决定；本切片 #57，请用户复核）：
--   自营运营：发货中心（fulfillment:ship）与改地址风控复核（fulfillment:risk_review）；
--   客服：改地址风控复核（管理后台首页客服待办含“改地址待人工复核”）；
--   仓库已有 fulfillment:ship、fulfillment:setting；管理员为 "*"。
-- 只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:ship'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:ship"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:risk_review'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:risk_review"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:risk_review'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 4 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:risk_review"') AND NOT JSON_CONTAINS(permissions, '"*"');
