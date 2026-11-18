-- 归属：channel-payment。平台 SPI 计划 M5（设计变更 platform-spi #852）：渠道对象 → 连接。
-- 新建支付 / 钱包订单 / Customer 时按业务身份选连接，结果回来写一行；之后签名不带连接的调用（查询、取消、退款、拒付）按
-- (provider, object_type, object_id) 找回连接，不按当前身份配置重新路由（退款回到原收款连接）。查不到（迁移前由旧实现建的对象）用默认连接。
CREATE TABLE payment_connection_binding (
  id             BIGINT       NOT NULL PRIMARY KEY,
  provider       VARCHAR(32)  NOT NULL COMMENT 'stripe / paypal',
  object_type    VARCHAR(16)  NOT NULL COMMENT 'PAYMENT / CHARGE / REFUND / DISPUTE / CUSTOMER / WALLET_ORDER',
  object_id      VARCHAR(128) NOT NULL COMMENT '渠道对象 id（PaymentIntent、charge / capture、refund、dispute、customer、PayPal 订单）',
  connection_id  VARCHAR(64)  NOT NULL,
  biz_code       VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '选连接时的业务身份',
  created_at     DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_object (provider, object_type, object_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '支付渠道对象所属连接';
