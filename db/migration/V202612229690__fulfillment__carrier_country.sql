-- 归属：fulfillment。中国站 C3-3c（设计 23 页 §5.7 第 4 条，变更 cn-#35）：承运商字典按站点国家区分。
-- 加可空列 country（为空 = 各站通用，如 OTHER）与 sort_order（买家自寄退货下拉的顺序，第一家为缺省选中）；
-- 美国站已有五家标 US，新增中国站九家快递（与快递鸟接入包 carriers() 一致）标 CN。
-- 中国快递的运单号格式未经快递公司文档核实，tracking_regex 先为空（只校验长度），核实后再补。
-- 商家发货与买家自寄退货只列 country 为空或等于站点国家的行。只加可空列与新行（前向兼容）。

ALTER TABLE carrier
  ADD COLUMN country    CHAR(2) NULL COMMENT '适用站点国家（ISO 3166-1），为空各站通用' AFTER name,
  ADD COLUMN sort_order INT     NULL COMMENT '买家自寄退货下拉顺序（小在前，空排最后）' AFTER country;

UPDATE carrier SET country = 'US', updated_at = UTC_TIMESTAMP(3),
       sort_order = CASE carrier_code WHEN 'USPS' THEN 1 WHEN 'UPS' THEN 2 WHEN 'FEDEX' THEN 3 WHEN 'DHL' THEN 4 ELSE 5 END
 WHERE carrier_code IN ('USPS', 'UPS', 'FEDEX', 'DHL', 'ONTRAC');

INSERT INTO carrier (carrier_code, name, country, sort_order, tracking_regex, tracking_url_template, seller_selectable, enabled, updated_at) VALUES
  ('SF',   '顺丰速运',     'CN', 1, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('ZTO',  '中通快递',     'CN', 2, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YTO',  '圆通速递',     'CN', 3, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('JD',   '京东快递',     'CN', 4, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YD',   '韵达快递',     'CN', 5, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('STO',  '申通快递',     'CN', 6, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('EMS',  'EMS',          'CN', 7, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('YZPY', '邮政快递包裹', 'CN', 8, NULL, NULL, 1, 1, UTC_TIMESTAMP(3)),
  ('JTSD', '极兔速递',     'CN', 9, NULL, NULL, 1, 1, UTC_TIMESTAMP(3));
