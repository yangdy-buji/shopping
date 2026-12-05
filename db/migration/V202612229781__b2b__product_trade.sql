-- 归属：b2b。化妆品规格表导入（b2b-#44）：产品的内部贸易信息——EXW 底价、交货条件、起订量与规格表原始行。
-- 只在后台给有 b2b:cost 的员工看；不进展示内容、站点快照、AI 知识与 web-b2b 接口。source_key 是导入清单里的产品键（幂等）。
CREATE TABLE b2b_product_trade (
  product_id      BIGINT         NOT NULL COMMENT '产品库产品 id',
  source_key      VARCHAR(64)    NULL     COMMENT '导入清单里的产品键（人工建的为空）',
  floor_price     DECIMAL(18,2)  NULL     COMMENT 'EXW 底价（单价）',
  currency        CHAR(3)        NULL     COMMENT '底价币种',
  incoterm        VARCHAR(8)     NULL     COMMENT '交货条件，如 EXW',
  moq_qty         INT            NULL     COMMENT '起订量（件）',
  source_ref      VARCHAR(255)   NULL     COMMENT '来源：文件名 / 工作表 / 行号',
  raw_json        JSON           NULL     COMMENT '规格表该行的全部原始列（表头 → 取值），内部留档',
  version         INT            NOT NULL DEFAULT 0,
  updated_by      BIGINT         NOT NULL,
  created_at      DATETIME(3)    NOT NULL,
  updated_at      DATETIME(3)    NOT NULL,
  PRIMARY KEY (product_id),
  UNIQUE KEY uk_b2b_product_trade_source (source_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 产品内部贸易信息（底价等，不公开）';
