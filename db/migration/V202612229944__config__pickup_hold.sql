-- 归属：config（sys_config）。门店自提的保留期（变更 cn-#144，设计 24 页 §5.5）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.pickup.hold-days', '7', 'INT', '备好后保留的营业日数，到期退款', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.pickup.remind-before-hours', '24', 'INT', '到期前多少小时提醒买家取货', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.pickup.extend-max-days', '7', 'INT', '店员累计最多可延长的营业日数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
