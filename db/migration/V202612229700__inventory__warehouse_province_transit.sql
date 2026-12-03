-- 归属：inventory。中国站 C3-3c（设计 23 页 §5.7 第 4 条，变更 cn-#35）：选仓规则 NEAREST_PROVINCE 用的“仓到省份时效表”。
-- 一行 = 一个仓发到一个省级行政区（区划代码前两位，如 33 浙江、54 西藏）的常规时效天数；没有行的仓在该规则里排在有行的仓之后。
-- 美国站不用（没有收货区划代码，规则不起作用）。中国站由运营按快递公司时效表配置（后台页随 C4-2，之前按 runbook 写库）。新表（前向兼容）。

CREATE TABLE warehouse_province_transit (
  warehouse_id   BIGINT       NOT NULL,
  province_code  CHAR(2)      NOT NULL COMMENT '省级行政区划代码前两位',
  transit_days   INT          NOT NULL COMMENT '常规时效（天）',
  updated_by     BIGINT       NOT NULL,
  updated_at     DATETIME(3)  NOT NULL,
  PRIMARY KEY (warehouse_id, province_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓到省份时效（中国站选仓按省份就近）';
