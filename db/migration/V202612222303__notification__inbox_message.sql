-- 归属：notification（通知与统计 §3、§5、§6：站内信；一期收尾 A3，设计变更 iteration-4 #311–#313）。
-- 相对设计 DDL：增加 message_no（= 发送日志消息号，INSERT IGNORE 幂等，重投不重复写），title / body 由 INBOX 模板渲染；
-- link 为站内相对路径（模板变量 link）。保留 180 天，由 notification.inbox-purge 任务清理。
CREATE TABLE inbox_message (
  id              BIGINT        NOT NULL PRIMARY KEY,
  message_no      VARCHAR(32)   NOT NULL COMMENT '发送日志消息号（实现补充，幂等）',
  recipient_type  VARCHAR(16)   NOT NULL COMMENT 'BUYER / ADMIN',
  recipient_id    BIGINT        NOT NULL,
  seller_id       BIGINT        NOT NULL DEFAULT 0 COMMENT '商家员工消息时填，买家为 0',
  category        VARCHAR(16)   NOT NULL COMMENT 'TRANSACTIONAL / MARKETING / OPS',
  title           VARCHAR(255)  NOT NULL,
  body            VARCHAR(2000) NOT NULL,
  link            VARCHAR(512)  NOT NULL DEFAULT '' COMMENT '站内跳转路径，如 /orders/{orderNo}',
  biz_type        VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '模板编码',
  biz_no          VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '业务号（请求号）',
  read_at         DATETIME(3)   NULL,
  created_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_message_no (message_no),
  KEY idx_recipient_unread (recipient_type, recipient_id, read_at, created_at),
  KEY idx_recipient_created (recipient_type, recipient_id, created_at),
  KEY idx_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '站内信，保留 180 天';

-- INBOX 模板（模板 id 段 3010–3029；subject = 标题、body = 正文，变量 link 为站内路径）
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3010, 'ORDER_CONFIRMED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Order {{orderNo}} confirmed',
   'Thanks for your order. We received your payment and will let you know when it ships.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3011, 'ORDER_CLOSED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Order {{parentOrderNo}} was closed',
   'Your order was closed: {{reasonText}}', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3012, 'ORDER_SHIPPED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Order {{orderNo}} has shipped',
   'A package from your order is on its way{{carrierLine}}.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3013, 'ORDER_DELIVERED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Order {{orderNo}} was delivered',
   'Your order was delivered. If something is wrong, you can start a return or contact us from the order page.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3014, 'AFTERSALE_UPDATE', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Your request {{aftersaleNo}} has changed',
   'Your return or refund request for order {{orderNo}} is now: {{statusText}}.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3015, 'REFUND_ISSUED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Refund issued: {{refundAmount}}',
   'We issued a refund of {{refundAmount}} for order {{orderNo}}. It usually appears on your statement within 5–10 business days.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3016, 'COUPON_NOTICE', 'INBOX', 'en-US', 'MARKETING', 'Your coupon expires soon',
   '{{couponName}} expires on {{validTo}}.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3017, 'CS_CASE_REPLIED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'New reply on your support request {{caseNo}}',
   'Our support team replied to your request. Open it to read the reply.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 事件映射：已有邮件映射追加 INBOX 渠道（ORDER_CONFIRMED 站内信按子单发，不按父单聚合）；新增只发站内信的映射（id 段 3010–3029）
UPDATE event_template_mapping SET channels = JSON_ARRAY_APPEND(channels, '$', 'INBOX'), updated_at = UTC_TIMESTAMP(3)
 WHERE event_type = 'OrderPaid' AND recipient_role = 'BUYER' AND template_code = 'ORDER_CONFIRMED' AND NOT JSON_CONTAINS(channels, '"INBOX"');
UPDATE event_template_mapping SET channels = JSON_ARRAY_APPEND(channels, '$', 'INBOX'), updated_at = UTC_TIMESTAMP(3)
 WHERE event_type = 'PackageShipped' AND recipient_role = 'BUYER' AND template_code = 'ORDER_SHIPPED' AND NOT JSON_CONTAINS(channels, '"INBOX"');
UPDATE event_template_mapping SET channels = JSON_ARRAY_APPEND(channels, '$', 'INBOX'), updated_at = UTC_TIMESTAMP(3)
 WHERE event_type = 'CaseReplied' AND recipient_role = 'BUYER' AND template_code = 'CS_CASE_REPLIED' AND NOT JSON_CONTAINS(channels, '"INBOX"');
INSERT IGNORE INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (3011, 'OrderClosed', 'BUYER', 'ORDER_CLOSED', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (3013, 'OrderDelivered', 'BUYER', 'ORDER_DELIVERED', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (3014, 'AftersaleStatusChanged', 'BUYER', 'AFTERSALE_UPDATE', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (3015, 'AftersaleRefunded', 'BUYER', 'REFUND_ISSUED', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (3016, 'CouponExpiring', 'BUYER', 'COUPON_NOTICE', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3));
