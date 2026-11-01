-- 归属：notification（通知与统计 §2、§5）。迭代 2：事件到模板的映射与交易邮件。
-- notification_order_digest：ORDER_CONFIRMED 按父单聚合一封（设计变更 iteration-2 #30）——每个子单的 OrderPaid 到达先登记一行，
-- 收齐 orderCountInParent 个子单后发送；支付方式摘要取自 PaySucceeded（同父单号，可能先于或晚于 OrderPaid 到达）。
-- 表中只存订单摘要（商品标题、金额），不存收件地址与支付卡号；发送日志仍只存地址哈希。
-- 关单后到账说明邮件（PAID_AFTER_CLOSED）由 RefundSucceeded（refundBizType = PAID_AFTER_CLOSED）触发（支付侧此时不发 PaySucceeded，直接全额退款，
-- 决定 #63）；退款事件不带买家，下单时由 OrderCreated 登记父单号 → 买家（kind = CREATED）。

CREATE TABLE event_template_mapping (
  id             BIGINT       NOT NULL PRIMARY KEY,
  event_type     VARCHAR(64)  NOT NULL,
  recipient_role VARCHAR(16)  NOT NULL COMMENT 'BUYER / SELLER / OPS / PROVIDER',
  template_code  VARCHAR(64)  NOT NULL,
  channels       JSON         NOT NULL COMMENT '["EMAIL","INBOX"]',
  condition_expr VARCHAR(255) NOT NULL DEFAULT '',
  enabled        TINYINT      NOT NULL DEFAULT 1,
  updated_at     DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_event_role_tpl (event_type, recipient_role, template_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '事件到模板的映射';

CREATE TABLE notification_order_digest (
  id              BIGINT       NOT NULL PRIMARY KEY,
  parent_order_no VARCHAR(32)  NOT NULL,
  order_no        VARCHAR(32)  NOT NULL COMMENT '子单号；支付方式摘要行为空串',
  kind            VARCHAR(16)  NOT NULL COMMENT 'ORDER（子单 OrderPaid 摘要）/ PAYMENT（PaySucceeded 支付方式摘要）/ CREATED（OrderCreated 父单买家）',
  user_id         BIGINT       NOT NULL DEFAULT 0,
  expected_count  INT          NOT NULL DEFAULT 0 COMMENT 'OrderPaid.orderCountInParent',
  payload         JSON         NOT NULL COMMENT '子单行与金额摘要，或支付方式品牌与尾号',
  created_at      DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_parent_order_kind (parent_order_no, order_no, kind)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'ORDER_CONFIRMED 按父单聚合的暂存';

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (1, 'OrderPaid', 'BUYER', 'ORDER_CONFIRMED', JSON_ARRAY('EMAIL'), 'aggregate:parentOrderNo', 1, UTC_TIMESTAMP(3)),
  (2, 'RefundSucceeded', 'BUYER', 'PAID_AFTER_CLOSED', JSON_ARRAY('EMAIL'), 'refundBizType == PAID_AFTER_CLOSED', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (101, 'ORDER_CONFIRMED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Order confirmed: {{parentOrderNo}}',
   'Thanks for your order!\n\nOrder number: {{parentOrderNo}}\nPlaced on: {{paidAt}}\n{{shipmentNote}}\n\n{{itemsText}}\n\nItems subtotal: {{itemAmount}}\nDiscounts: {{discountAmount}}\nShipping: {{freightAmount}}\nSales tax: {{taxAmount}}{{taxNote}}\n{{regulatoryFeeLine}}Order total: {{payAmount}}\nPaid with: {{paymentMethod}}\n\nThis email is your receipt. View your order: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (102, 'PAID_AFTER_CLOSED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'About your payment for order {{parentOrderNo}}',
   'We received your payment of {{paidAmount}} for order {{parentOrderNo}}, but the order had already been canceled because the payment window had passed.\n\nThe full amount is being refunded to your original payment method automatically. Refunds usually appear within 5–10 business days.\n\nIf you still want these items, please place a new order: {{shopUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
