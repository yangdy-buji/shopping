-- 归属：fulfillment。中国站 C3-3b（设计 23 页 §5.7，变更 cn-#34）：发货地址（同时是退货收件地址）支持中国地址——
-- 省份名放宽到 32 字符，加国家、区县与行政区划代码；快递鸟电子面单要求寄件人省市区齐全与手机号。
-- 只放宽列、只加可空列（前向兼容）；美国站新列为空，国家为空时按站点国家。

-- migration-compat: allow 只放宽 state 长度（CHAR(2) → VARCHAR(32)），旧代码写两位州代码照常可用
ALTER TABLE ship_from_address
  MODIFY COLUMN state       VARCHAR(32) NOT NULL COMMENT '州（美国两位代码）/ 省份名（中国）',
  ADD COLUMN    country     CHAR(2)     NULL COMMENT '国家（ISO 3166-1），为空按站点国家' AFTER zip,
  ADD COLUMN    district    VARCHAR(64) NULL COMMENT '区 / 县（中国地址），美国站为空' AFTER city,
  ADD COLUMN    region_code CHAR(6)     NULL COMMENT '行政区划代码（区县级 6 位，中国地址），美国站为空' AFTER district;
