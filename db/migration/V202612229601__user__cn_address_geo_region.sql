-- 归属：user。中国站 C0-5（设计 23 页 §5.5，变更 cn-#6、cn-#24）：中国地址的区县与行政区划代码，行政区划表 geo_region。
-- 只加列、只加表（前向兼容）；美国站新列为空、geo_region 不使用。

ALTER TABLE user_address
  ADD COLUMN district    VARCHAR(64) NULL COMMENT '区 / 县（中国地址），美国站为空' AFTER city,
  ADD COLUMN region_code CHAR(6)     NULL COMMENT '行政区划代码（区县级 6 位，中国地址），美国站为空' AFTER district;

-- 行政区划（民政部县以上行政区划代码）：省 level 1、地级 level 2、县级 level 3；直辖市与不设区的地级市允许缺中间一级（叶子即可下单）。
-- 数据由后续迁移按民政部发布的版本种入，来源与版本写在那份迁移的注释里（设计 §8 待定：每年调整的方式）。
CREATE TABLE geo_region (
  code        CHAR(6)     NOT NULL PRIMARY KEY COMMENT '行政区划代码',
  name        VARCHAR(64) NOT NULL,
  level       TINYINT     NOT NULL COMMENT '1 省级、2 地级、3 县级',
  parent_code CHAR(6)     NULL COMMENT '上级代码，省级为空',
  sort_order  INT         NOT NULL DEFAULT 0,
  enabled     TINYINT     NOT NULL DEFAULT 1 COMMENT '撤销的区划置 0（老地址仍可展示，新地址不可选）',
  created_at  DATETIME(3) NOT NULL,
  updated_at  DATETIME(3) NOT NULL,
  KEY idx_parent (parent_code, enabled, sort_order)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '中国行政区划（地址三级联动与校验）';

-- data_inventory：地址簿新增两列含个人信息
UPDATE data_inventory
   SET field_name = 'receiver_name,phone,address_line1,address_line2,city,district,region_code,region,postal_code'
 WHERE module = 'user' AND table_name = 'user_address';
-- 发货单的新明文列（迁移 V202612229602，fulfillment）
UPDATE data_inventory
   SET field_name = 'receiver_snapshot,receiver_city,receiver_state,receiver_zip,receiver_province,receiver_district,receiver_region_code'
 WHERE module = 'fulfillment' AND table_name = 'delivery_order';
