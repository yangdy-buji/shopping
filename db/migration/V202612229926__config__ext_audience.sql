-- 归属：config。统一标记第 1 期（变更 iteration-5 #1056）：标签定义增加受众规则，预置测试标 plat.test。
--   audience_tag：打了本标签的商品只对带有该会员标的登录用户开放（详情、加购、结算、提交同一判定），并且不进搜索、列表、站点地图与商品流；为空表示不限。
--   plat.test 的受众就是它自己：测试商品只有测试用户能看能买，由此产生的订单由系统打同一个标，统计按它排除。
ALTER TABLE ext_definition ADD COLUMN audience_tag VARCHAR(96) NULL COMMENT '受众：需要的会员标签编码，空为不限' AFTER capabilities;

INSERT INTO ext_definition (code, owner_type, owner_id, kind, value_type, enum_values, targets, writable_by, buyer_visible, seller_visible, propagate, capabilities, audience_tag, required_on_purchase, max_length, status, version, effective_from, created_by, created_at, updated_at) VALUES
  ('plat.test', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER','USER','PARENT_ORDER','ORDER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('OFFER','ORDER_ITEM','PARENT_ORDER','ORDER','FULFILLMENT','AFTERSALE'), JSON_OBJECT('SEARCHABLE', false), 'plat.test', 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
