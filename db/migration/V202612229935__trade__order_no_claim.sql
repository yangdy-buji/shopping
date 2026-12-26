-- 归属：trade。订单号占号（订单号缩短，变更 iteration-5 #1058）：父单号与子单号改为“字母 + yyMMdd + 6 位随机数字”，
-- 使用前先在这里插入一行，主键冲突即换一个号重试。已有的 22 位旧单号长度不同，不会相撞，不迁移。
CREATE TABLE order_no_claim (
  order_no    VARCHAR(32)  NOT NULL COMMENT '父单号（P…）或子单号（S…）',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '订单号占号';
