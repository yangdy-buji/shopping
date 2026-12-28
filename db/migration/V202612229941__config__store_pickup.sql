-- 归属：config（feature_flag、sys_config、ext_definition）。门店自提（变更 cn-#144，设计 24 页 §5.8）：总开关缺省关，打开须用户同意。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('fulfillment.pickup', 0, NULL, '门店自提（只在中国站生效）：关闭后结算页不再出现到店自提，已下的自提单照常处理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.pickup.default-prep-minutes', '120', 'INT', '门店没填备货时长时的缺省值（分钟，只累计营业时间）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.pickup.self-max-amount', '500', 'STRING', '自助取件的订单实付上限（元）；超过的须由店员交货', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 单个商品（按款或按 offer）关闭自提：后台标签页打标，结算时判定；不进能力位，不影响搜索与加购
INSERT INTO ext_definition (code, owner_type, owner_id, kind, value_type, enum_values, targets, writable_by, buyer_visible, seller_visible, propagate, capabilities, required_on_purchase, max_length, status, version, effective_from, created_by, created_at, updated_at) VALUES
  ('plat.no_pickup', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('OFFER'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
