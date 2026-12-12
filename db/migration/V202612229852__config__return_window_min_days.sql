-- 归属：config。无理由退货天数下限（中国站变更 cn-#64）：商品报价快照的退货天数少于它时按它算截止；缺省 0 = 不设下限（美国站行为不变），
-- 中国站由 site-init 写 7（《网络购买商品七日无理由退货暂行办法》）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('aftersale.return-window-min-days', '0', 'INT', '无理由退货天数下限（天；0 = 不设下限；中国站 7）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
