-- 归属：user（admin_role）。自提工作台权限（变更 cn-#144）授予预置角色：自营运营、客服、客服主管（同服务券核销）；管理员为 "*"。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:pickup'), updated_at = UTC_TIMESTAMP(3)
 WHERE preset = 1 AND JSON_CONTAINS(permissions, '"fulfillment:voucher:redeem"') AND NOT JSON_CONTAINS(permissions, '"fulfillment:pickup"') AND NOT JSON_CONTAINS(permissions, '"*"');
