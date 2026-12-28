-- 归属：config。自提差价上限（变更 cn-#144）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.pickup.due-max-amount', '50', 'STRING', '备好时可登记的到店补差价上限（元），防止输错', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
