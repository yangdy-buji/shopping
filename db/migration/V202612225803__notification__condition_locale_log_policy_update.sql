-- 归属：notification。id 段 5800–5819。变更 iteration-5 #525–#530、#551：
-- ① 发送日志记所用语言（重投取同一语言的同一版本）与查询索引；② POLICY_UPDATE 分批告知进度表、模板、映射；③ 游客工单回复模板。
ALTER TABLE notification_send_log
  ADD COLUMN template_locale VARCHAR(16) NOT NULL DEFAULT 'en-US' COMMENT '所用模板语言' AFTER template_version,
  ADD KEY idx_address_created (address_hash, created_at),
  ADD KEY idx_template_created (template_code, created_at);

-- 运营可编辑的过滤条件单独一列：condition_expr 里的种子是监听器代码已实现的判定说明（引用事件字段，如 consentRequired == true、aggregate:…），
-- 发送时拿模板变量去解释会全部不成立，所以保持只读说明；filter_expr 才在发送前解释执行（变更 iteration-5 #528）。
ALTER TABLE event_template_mapping
  ADD COLUMN filter_expr VARCHAR(255) NOT NULL DEFAULT '' COMMENT '运营设置的发送前过滤（只引用模板变量或 tag:），空 = 不过滤' AFTER condition_expr;

CREATE TABLE notification_broadcast (
  id            BIGINT       NOT NULL PRIMARY KEY AUTO_INCREMENT,
  event_id      VARCHAR(64)  NOT NULL COMMENT '触发事件号（幂等）',
  template_code VARCHAR(64)  NOT NULL,
  slug          VARCHAR(128) NOT NULL COMMENT '政策页',
  version_no    INT          NOT NULL,
  effective_at  DATETIME(3)  NOT NULL COMMENT '新版生效时间（写进邮件）',
  status        VARCHAR(16)  NOT NULL COMMENT 'RUNNING / DONE',
  cursor_id     BIGINT       NOT NULL DEFAULT 0 COMMENT '已处理到的买家 id（主键翻页）',
  sent_count    INT          NOT NULL DEFAULT 0,
  failed_count  INT          NOT NULL DEFAULT 0,
  version       INT          NOT NULL DEFAULT 0,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_event (event_id),
  KEY idx_status (status, id)
) COMMENT '分批限速告知的进度，每封的结果在发送日志';

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5800, 'CmsPagePublished', 'BUYER', 'POLICY_UPDATE', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (5800, 'POLICY_UPDATE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We are updating our {{policyName}}',
   'We are updating our {{policyName}}. The new version takes effect on {{effectiveDate}}.\n\nRead the new version: {{policyUrl}}\n\nYou are receiving this service message because you have an account with us.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5801, 'CS_GUEST_REPLY', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Reply to your request {{caseNo}}',
   'Our support team replied to your request {{caseNo}}:\n\n{{message}}\n\nTo continue, reply to this email or contact us again and include the request number.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
