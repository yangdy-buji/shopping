-- 归属：merchant。门店自提（变更 cn-#144，设计 24 页 §5.8）：中国地址、电话、营业时间、关联发货点与自提设置。
-- 只加可空列与带缺省的列、放宽 state（中国站存省级名称），旧版本照常读写。
-- migration-compat: allow 只放宽 state 长度（CHAR(2) → VARCHAR(32)），旧代码写两位州代码照常可用
ALTER TABLE store
  MODIFY COLUMN state         VARCHAR(32)  NOT NULL COMMENT '美国两位州代码；中国为省级名称',
  ADD COLUMN district             VARCHAR(64)  NULL COMMENT '区县（中国站）',
  ADD COLUMN region_code          CHAR(6)      NULL COMMENT '6 位行政区划代码（中国站）',
  ADD COLUMN phone                VARCHAR(32)  NULL COMMENT '门店电话（公开信息，不是个人信息）',
  ADD COLUMN business_hours       JSON         NULL COMMENT '营业时间：每周时段与临时停业日期',
  ADD COLUMN staffed_hours        JSON         NULL COMMENT '店员在店时间，须在营业时间内',
  ADD COLUMN warehouse_id         BIGINT       NULL COMMENT '关联的发货点（inventory 仓库编号，不建外键）；自提与快递共用库存',
  ADD COLUMN pickup_enabled       TINYINT      NOT NULL DEFAULT 0 COMMENT '开通到店自提',
  ADD COLUMN self_pickup_enabled  TINYINT      NOT NULL DEFAULT 0 COMMENT '允许买家自助扫码取件',
  ADD COLUMN pickup_prep_minutes  INT          NULL COMMENT '备货时长（分钟，只累计营业时间）；为空取站点缺省',
  ADD COLUMN pickup_note          VARCHAR(255) NULL COMMENT '取货说明（给买家看）',
  ADD UNIQUE KEY uk_warehouse (warehouse_id);
