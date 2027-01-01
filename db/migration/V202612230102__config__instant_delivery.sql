-- 归属：config（feature_flag、sys_config、ext_definition）。同城即时配送（变更 cn-#170，设计 24 页 §6）：总开关缺省关，打开须用户同意。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('fulfillment.instant', 0, NULL, '同城即时配送（只在中国站生效）：关闭后结算页不再出现即时配送，已下的单照常处理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.instant.default-prep-minutes', '30', 'INT', '门店没填即时配送备货时长时的缺省值（分钟，只累计营业时间）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.instant.max-distance-meters', '10000', 'INT', '平台允许的最远配送距离（直线，米）；商家设得更远也按它', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.instant.max-weight-kg', '20', 'INT', '一单的重量上限（公斤）；达达、UU 跑腿最多 20', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 单个商品（按款或按 offer）关闭即时配送，用法同 plat.no_pickup
INSERT INTO ext_definition (code, owner_type, owner_id, kind, value_type, enum_values, targets, writable_by, buyer_visible, seller_visible, propagate, capabilities, required_on_purchase, max_length, status, version, effective_from, created_by, created_at, updated_at) VALUES
  ('plat.no_instant', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT','OFFER'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, JSON_ARRAY('OFFER'), NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
