-- 归属：config。中国站设计 §5.8（变更 cn-#10、#37）：价内含税的税率表，逗号分隔的 税收分类编码=税率（小数），运费用键 SHIPPING，
-- 例 1090511010000000000=0.13,SHIPPING=0.09。不设缺省值（税率取决于一般纳税人还是小规模纳税人，§7 第 9 项，待会计确认）：
-- 空表时中国站商品不能上架、不能结算。美国站（价外税）不读。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('tax.cn-inclusive.rates', '', 'STRING', '价内含税税率表（中国站）：税收分类编码=税率，逗号分隔，运费键 SHIPPING；空 = 未配置，商品不能上架与结算', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
