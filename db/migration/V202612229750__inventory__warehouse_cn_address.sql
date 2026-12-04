-- 归属：inventory。中国站 C4-2d2（设计 23 页 §5.7，变更 cn-#47）：仓库主数据地址支持中国地址——
-- 与发货地址 ship_from_address（cn-#34）同一约定：state 放省份名（放宽到 32 字符），加区县与 6 位行政区划代码；
-- 中国地址邮编选填（存空串）。只放宽列、只加可空列（前向兼容）；美国站新列为空。

-- migration-compat: allow 只放宽 state 长度（CHAR(2) → VARCHAR(32)），旧代码写两位州代码照常可用
ALTER TABLE warehouse
  MODIFY COLUMN state       VARCHAR(32) NOT NULL COMMENT '州（美国两位代码）/ 省份名（中国）',
  ADD COLUMN    district    VARCHAR(64) NULL COMMENT '区 / 县（中国地址），美国站为空' AFTER city,
  ADD COLUMN    region_code CHAR(6)     NULL COMMENT '行政区划代码（区县级 6 位，中国地址），美国站为空' AFTER district;
