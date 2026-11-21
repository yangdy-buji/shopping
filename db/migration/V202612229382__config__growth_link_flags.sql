-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 G4（设计变更 platform-spi #754 起）：link-in-bio、商品不可售暂停排期帖、渠道券码的开关（默认关闭）与参数。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('growth.bio', 0, NULL, '主页链接页（买家站 /bio）：关闭时页面为空；Instagram / TikTok 帖子发布后自动置顶条目也不写', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.offer-pause', 0, NULL, '商品下架或无货时暂停引用它的排期帖（删除未执行的发布任务），恢复可售时只建议重新排期', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.channel-coupon', 0, NULL, '帖子变体的渠道专属券码（经营销中心按券模板生成公开码，写进文案）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('growth.bio.pin-days', '14', 'INT', 'Instagram / TikTok 帖子发布后在主页链接页置顶的天数（过期自动下线）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.bio.max-entries', '20', 'INT', '主页链接页最多展示的条目数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.coupon.max-redemptions', '200', 'INT', '渠道券码的总兑换次数上限（防优惠券网站收录后被滥用）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.coupon.prefix', 'VS', 'STRING', '渠道券码前缀（后接 6 位随机字母数字）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.coupon.budget', '200.00', 'STRING', '平台承担的券模板发码时、活动未设预算时每个码的预算（美元）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
