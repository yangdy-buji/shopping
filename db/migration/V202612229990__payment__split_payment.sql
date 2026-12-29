-- 归属：payment。多商家中国站（iteration-5 #1071）：平台入驻订单合单支付的子单，货款冻结在商家的渠道账户里，按结算单分账。前向兼容：新表、可空列与配置行。
CREATE TABLE pay_split (
  split_no           VARCHAR(40)   NOT NULL PRIMARY KEY COMMENT '子单号 = 支付流水号_两位序号，也是渠道侧的商户订单号与分账单号',
  txn_no             VARCHAR(32)   NOT NULL COMMENT '合单的支付流水号；支付没成功的子单不参与结算',
  order_no           VARCHAR(32)   NOT NULL COMMENT '交易子单号',
  seller_id          BIGINT        NOT NULL,
  provider           VARCHAR(32)   NOT NULL,
  channel_account_id VARCHAR(64)   NOT NULL COMMENT '收款商家的渠道账户号',
  amount             DECIMAL(18,2) NOT NULL COMMENT '买家为这笔子单付的钱',
  subsidy            DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '下单时声明的平台补差（平台出资的优惠）',
  refunded           DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '已退给买家',
  currency           CHAR(3)       NOT NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'HELD 冻结 / SETTLING 分账中 / SETTLED 已分账',
  bill_no            VARCHAR(32)   NULL COMMENT '分账所属的结算单',
  subsidy_paid       DECIMAL(18,2) NULL COMMENT '分账时实际补差',
  subsidized         TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 补差已到账',
  platform_amount    DECIMAL(18,2) NULL COMMENT '平台分走的金额，其余解冻给商家',
  given_back         DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '分账后买家退款时，平台已退回给商家的',
  settled_at         DATETIME(3)   NULL,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_txn_order (txn_no, order_no),
  KEY idx_order (order_no),
  KEY idx_bill (bill_no),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '合单支付子单与分账';

ALTER TABLE refund_order
  ADD COLUMN split_no VARCHAR(40) NULL COMMENT '合单支付退的是哪一笔子单（pay_split）',
  ADD COLUMN give_back DECIMAL(18,2) NULL COMMENT '分账后退款：平台先退回给商家的服务费',
  ADD COLUMN give_back_done TINYINT NOT NULL DEFAULT 0 COMMENT '1 = 服务费已退回',
  ADD KEY idx_split (split_no);

-- 微信支付平台收付通：只收平台入驻订单（由提供方能力判断，不靠优先级）；缺省停用，中国站由 site-init 启用本站币种的行。
INSERT INTO provider_route (id, provider, conditions, priority, enabled, updated_by, created_at, updated_at) VALUES
(103, 'wechatpay-ecommerce', JSON_OBJECT('methods', JSON_ARRAY('WECHAT_PAY'), 'currencies', JSON_ARRAY('CNY'), 'minAmount', '0.01'), 10, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
