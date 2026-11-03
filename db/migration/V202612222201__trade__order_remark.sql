-- 订单内部备注（phase1-closeout A13，iteration-4 #336；06-交易“商家侧：内部备注与订单导出（G7）”）。
-- 仅商家与平台可见，买家不可见；只追加不修改。order_no 而非设计的 order_id（订单以单号为业务主键）。
CREATE TABLE order_remark (
  id           BIGINT        NOT NULL PRIMARY KEY,
  order_no     VARCHAR(32)   NOT NULL,
  seller_id    BIGINT        NOT NULL,
  operator_id  BIGINT        NOT NULL,
  content      VARCHAR(1000) NOT NULL,
  created_at   DATETIME(3)   NOT NULL,
  KEY idx_order (order_no, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '订单内部备注，仅商家与平台可见';
