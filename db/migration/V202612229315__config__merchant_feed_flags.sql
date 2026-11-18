-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 K4（设计变更 platform-spi #440–#459）：Google Merchant Center 商品 feed。
-- 开关默认关闭：关闭时生成任务跳过、买家站 /feeds/google-merchant.xml 返回 404；dev / staging 打开验证，上线后在 Merchant Center 登记 feed 地址前打开。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('search.merchant-feed', 0, NULL, 'Google Merchant Center 商品 feed：生成与公开出口（/feeds/google-merchant.xml）；关闭时任务跳过、出口 404', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('search.merchant-feed.store-brand', 'vsmall', 'STRING', '商品 feed 中无品牌商品申报的店铺品牌（无 GTIN 且无品牌时填此值并标 identifier_exists = no）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('search.merchant-feed.utm-campaign', 'gmc_free_listings', 'STRING', '商品 feed 链接的 utm_campaign（utm_source = google_shopping、utm_medium = feed 固定）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
