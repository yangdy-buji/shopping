-- 归属：user（隐私子包；用户、商家与权限“隐私请求”表结构；隐私与合规（美国）“权利请求编排”“留存期限”“法律保留”）。
-- 一期收尾 A1，设计变更 iteration-4 #305–#309：
--   privacy_task：设计 DDL 的唯一键写成 (request_no, module, action) 而列名是 service，这里统一为 module（模块 id）；
--   data_inventory：个人数据清单，迁移预置；handler = 执行处理器的模块（user / notification / cs），RETAINED = 按法律或税务豁免保留（不派发删除）；
--   legal_hold：法律保留（范围 USER / ORDER / CASE），删除执行器与到期删除任务在删除前检查；
--   privacy_request 追加 due_reminded_at（45 天到期前提醒只发一次）、completion_note，以及访客 id 索引（退出请求合并按访客查）。
CREATE TABLE privacy_task (
  id               BIGINT        NOT NULL PRIMARY KEY,
  request_no       VARCHAR(32)   NOT NULL,
  module           VARCHAR(32)   NOT NULL COMMENT '执行模块：user / notification / cs；豁免保留的模块（trade / payment / fulfillment / aftersale / settlement）只登记 NOT_APPLICABLE',
  action           VARCHAR(16)   NOT NULL COMMENT 'EXPORT / DELETE / CORRECT',
  status           VARCHAR(16)   NOT NULL COMMENT 'PENDING / DONE / FAILED / NOT_APPLICABLE',
  retained_reason  VARCHAR(255)  NULL COMMENT '按法定留存、安全例外或法律保留保留的说明',
  result           JSON          NULL COMMENT '处理条数等（不含个人信息）',
  attempts         INT           NOT NULL DEFAULT 0,
  last_error       VARCHAR(512)  NULL,
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_request_module_action (request_no, module, action),
  KEY idx_status_updated (status, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '隐私请求在各模块的执行进度';

CREATE TABLE data_inventory (
  id                     BIGINT        NOT NULL PRIMARY KEY,
  module                 VARCHAR(32)   NOT NULL,
  table_name             VARCHAR(64)   NOT NULL,
  field_name             VARCHAR(255)  NOT NULL COMMENT '字段（逗号分隔）',
  category               VARCHAR(32)   NOT NULL COMMENT 'IDENTIFIER / CONTACT / ADDRESS / COMMERCIAL / PAYMENT / DEVICE / COMMUNICATION / CONSENT / SECURITY',
  is_sensitive           TINYINT       NOT NULL DEFAULT 0,
  retention              VARCHAR(64)   NOT NULL COMMENT '留存期限（隐私与合规“留存期限”建议值）',
  deletion_method        VARCHAR(16)   NOT NULL COMMENT 'DELETE / ANONYMIZE / RETAIN',
  legal_hold_applicable  TINYINT       NOT NULL DEFAULT 1,
  handler                VARCHAR(16)   NOT NULL COMMENT '删除请求的处理模块：user / notification / cs；RETAINED = 法定或税务保留',
  retained_reason        VARCHAR(255)  NULL,
  created_at             DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_module_table (module, table_name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '个人数据清单：删除请求派发与留存任务以它为准';

CREATE TABLE legal_hold (
  id             BIGINT        NOT NULL PRIMARY KEY,
  hold_no        VARCHAR(32)   NOT NULL,
  scope_type     VARCHAR(16)   NOT NULL COMMENT 'USER / ORDER / CASE',
  scope_id       VARCHAR(64)   NOT NULL COMMENT '买家 id、订单号或工单号',
  reason         VARCHAR(255)  NOT NULL,
  created_by     BIGINT        NOT NULL,
  created_at     DATETIME(3)   NOT NULL,
  released_by    BIGINT        NULL,
  released_at    DATETIME(3)   NULL,
  release_reason VARCHAR(255)  NULL,
  version        INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_hold_no (hold_no),
  KEY idx_scope (scope_type, scope_id, released_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '法律保留：生效期间跳过删除请求与到期删除';

ALTER TABLE privacy_request
  ADD COLUMN due_reminded_at DATETIME(3) NULL COMMENT '到期前提醒已发送时间（只发一次）',
  ADD COLUMN completion_note VARCHAR(500) NULL COMMENT '完成说明（含保留例外摘要），回执邮件使用',
  ADD KEY idx_visitor (subject_visitor_id),
  ADD KEY idx_type_status (`type`, status);

-- 个人数据清单（上线前合规清单要求逐字段登记；含点名补登的 auth_session（设备与地区）、open_api_key、legal_hold）。
-- 订单、发货、售后、支付与账本记录按法律或税务豁免保留（7 年，主流电商做法），删除请求不派发处理器，在回执中注明。
INSERT INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (1,  'user', 'user', 'email,phone,nickname,avatar_url,password_hash', 'IDENTIFIER', 0, 'until account closure', 'ANONYMIZE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (2,  'user', 'user_identity', 'provider,provider_subject', 'IDENTIFIER', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (3,  'user', 'user_address', 'receiver_name,phone,address_line1,address_line2,city,region,postal_code', 'ADDRESS', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (4,  'user', 'auth_session', 'device_id,device_label,ip_region', 'DEVICE', 0, '1 year after expiry', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (5,  'user', 'otp_challenge', 'target_hash,ip,device_id', 'SECURITY', 0, '30 days', 'DELETE', 0, 'user', NULL, UTC_TIMESTAMP(3)),
  (6,  'user', 'consent_record', 'subject_id,ip,user_agent', 'CONSENT', 0, '4 years after withdrawal', 'RETAIN', 1, 'RETAINED', 'Consent and opt-out evidence kept to prove compliance (4 years)', UTC_TIMESTAMP(3)),
  (7,  'user', 'consent_state', 'subject_id,purpose,status', 'CONSENT', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (8,  'user', 'customer_lifecycle', 'user_id,first_paid_at,last_paid_at', 'COMMERCIAL', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (9,  'user', 'risk_decision', 'actor_id,ip,device_id', 'SECURITY', 0, '90 days', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception (90 days)', UTC_TIMESTAMP(3)),
  (10, 'user', 'risk_blocklist', 'value_hash', 'SECURITY', 0, 'until removed', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception (hashed values only)', UTC_TIMESTAMP(3)),
  (11, 'user', 'refund_risk_event', 'buyer_id', 'SECURITY', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception', UTC_TIMESTAMP(3)),
  (12, 'user', 'chargeback_risk_event', 'user_id', 'SECURITY', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception', UTC_TIMESTAMP(3)),
  (13, 'user', 'operation_log', 'account_id,ip,user_agent', 'SECURITY', 0, '1 year (financial actions 7 years)', 'RETAIN', 1, 'RETAINED', 'Audit log retained for security and legal obligations', UTC_TIMESTAMP(3)),
  (14, 'user', 'privacy_request', 'subject_user_id,subject_email_hash,subject_visitor_id', 'IDENTIFIER', 0, '24 months', 'RETAIN', 1, 'RETAINED', 'Records of privacy requests kept for 24 months (CCPA record keeping)', UTC_TIMESTAMP(3)),
  (15, 'user', 'legal_hold', 'scope_id,reason', 'SECURITY', 0, 'until released', 'RETAIN', 1, 'RETAINED', 'Legal hold records', UTC_TIMESTAMP(3)),
  (16, 'user', 'open_api_key', 'name,last_used_at', 'SECURITY', 0, 'until revoked + 1 year', 'RETAIN', 0, 'RETAINED', 'Merchant credentials, no buyer data', UTC_TIMESTAMP(3)),
  (18, 'user', 'risk_identity_link', 'identity_hash,user_id', 'SECURITY', 0, '365 days', 'RETAIN', 1, 'RETAINED', 'Fraud prevention and security exception (hashed values only)', UTC_TIMESTAMP(3)),
  (17, 'user', 'email_change_request', 'old_email_cipher,new_email_cipher', 'CONTACT', 1, '30 days', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3)),
  (20, 'notification', 'inbox_message', 'title,body', 'COMMUNICATION', 0, '180 days', 'DELETE', 1, 'notification', NULL, UTC_TIMESTAMP(3)),
  (21, 'notification', 'notification_send_log', 'address_hash', 'COMMUNICATION', 0, '2 years', 'RETAIN', 1, 'RETAINED', 'Delivery log keeps only hashed addresses and template codes (2 years)', UTC_TIMESTAMP(3)),
  (22, 'notification', 'suppression_list', 'address_hash', 'CONSENT', 0, 'indefinite', 'RETAIN', 0, 'RETAINED', 'Suppression list must be kept to honor unsubscribes (hash only)', UTC_TIMESTAMP(3)),
  (30, 'cs', 'cs_case', 'requester_id,subject', 'COMMUNICATION', 0, '2 years after closure', 'ANONYMIZE', 1, 'cs', NULL, UTC_TIMESTAMP(3)),
  (31, 'cs', 'cs_case_event', 'content', 'COMMUNICATION', 0, '2 years after closure', 'ANONYMIZE', 1, 'cs', NULL, UTC_TIMESTAMP(3)),
  (32, 'cs', 'cs_contact', 'contact_cipher,email_hash', 'CONTACT', 1, '2 years after closure', 'DELETE', 1, 'cs', NULL, UTC_TIMESTAMP(3)),
  (33, 'cs', 'compensation_order', 'buyer_id', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Financial record kept 7 years (tax and accounting)', UTC_TIMESTAMP(3)),
  (40, 'trade', 'parent_order', 'user_id,receiver snapshot', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Order records kept 7 years for tax and accounting', UTC_TIMESTAMP(3)),
  (41, 'trade', 'trade_order', 'user_id,receiver_cipher', 'ADDRESS', 1, '7 years', 'RETAIN', 1, 'RETAINED', 'Order records kept 7 years for tax and accounting', UTC_TIMESTAMP(3)),
  (42, 'trade', 'order_address_change', 'old_cipher,new_cipher', 'ADDRESS', 1, '7 years', 'RETAIN', 1, 'RETAINED', 'Order records kept 7 years for tax and accounting', UTC_TIMESTAMP(3)),
  (43, 'fulfillment', 'delivery_order', 'receiver_cipher', 'ADDRESS', 1, '2 years', 'RETAIN', 1, 'RETAINED', 'Shipping records kept for carrier claims and tax (2 years)', UTC_TIMESTAMP(3)),
  (44, 'aftersale', 'aftersale_order', 'user_id,evidence', 'COMMERCIAL', 0, '2 years after closure', 'RETAIN', 1, 'RETAINED', 'Return and refund records kept for accounting and disputes', UTC_TIMESTAMP(3)),
  (45, 'payment', 'pay_order', 'user_id,card last4,payment identity hash', 'PAYMENT', 1, '7 years', 'RETAIN', 1, 'RETAINED', 'Payment and refund records kept 7 years (tax, accounting, chargebacks)', UTC_TIMESTAMP(3)),
  (46, 'settlement', 'ledger_journal', 'biz_no', 'COMMERCIAL', 0, '7 years', 'RETAIN', 1, 'RETAINED', 'Accounting records kept 7 years', UTC_TIMESTAMP(3));
