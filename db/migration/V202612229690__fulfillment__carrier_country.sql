-- 归属：fulfillment。中国站 C3-3c（设计 23 页 §5.7 第 4 条，变更 cn-#35）：承运商字典按站点国家区分。
-- 加可空列 country（为空 = 各站通用，如 OTHER）；美国站已有五家标 US，新增中国站九家快递（与快递鸟接入包 carriers() 一致）标 CN。
-- 商家发货与买家自寄退货只列 country 为空或等于站点国家的行。只加可空列与新行（前向兼容）。

ALTER TABLE carrier
  ADD COLUMN country CHAR(2) NULL COMMENT '适用站点国家（ISO 3166-1），为空各站通用' AFTER name;

UPDATE carrier SET country = 'US', updated_at = UTC_TIMESTAMP(3)
 WHERE carrier_code IN ('USPS', 'UPS', 'FEDEX', 'DHL', 'ONTRAC');

INSERT INTO carrier (carrier_code, name, country, tracking_regex, tracking_url_template, seller_selectable, enabled, updated_at) VALUES
  ('SF',   '顺丰速运',     'CN', '^SF[0-9]{12,13}$',                         NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('ZTO',  '中通快递',     'CN', '^[0-9]{12,15}$',                           NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YTO',  '圆通速递',     'CN', '^YT[0-9]{13,17}$',                         NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('STO',  '申通快递',     'CN', '^[0-9]{12,15}$',                           NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YD',   '韵达快递',     'CN', '^[0-9]{13,15}$',                           NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('JD',   '京东快递',     'CN', '^JD[0-9A-Z]{13,18}$',                      NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('EMS',  'EMS',          'CN', '^([A-Z]{2}[0-9]{9}[A-Z]{2}|[0-9]{13})$',   NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YZPY', '邮政快递包裹', 'CN', '^[0-9]{13}$',                              NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('JTSD', '极兔速递',     'CN', '^JT[0-9]{13}$',                            NULL, 1, 1, UTC_TIMESTAMP(3));
