-- 迭代 5 切片 5A（服务券与数字凭证）权限授予预置角色（变更 iteration-5 #13，请用户确认）：
--   自营运营：核销台（fulfillment:voucher:redeem）、凭证池（fulfillment:credential）、门店管理（merchant:store）；
--   客服：核销台（客服可代撤销与查核销记录）；管理员为 "*"。只追加不存在的权限点，运营在后台改过的角色不受影响。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:voucher:redeem'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (2, 4) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:voucher:redeem"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:credential'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:credential"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'merchant:store'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"merchant:store"') AND NOT JSON_CONTAINS(permissions, '"*"');
