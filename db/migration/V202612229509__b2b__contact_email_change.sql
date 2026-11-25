-- 归属：b2b。更正邮箱的短留存记录（设计 22-B2B 贸易站 §5.1，b2b-#39）：给旧地址的通知补投、主管 7 天内撤销用。30 天后由 b2b.retention 删除，匿名化联系人时一并删。
CREATE TABLE b2b_contact_email_change (
  id                BIGINT          NOT NULL COMMENT '雪花 id',
  contact_id        BIGINT          NOT NULL,
  old_email_cipher  VARBINARY(512)  NOT NULL COMMENT '旧邮箱密文',
  old_email_hash    CHAR(64)        NOT NULL COMMENT '旧邮箱的 HMAC',
  new_email_hash    CHAR(64)        NOT NULL COMMENT '新邮箱的 HMAC；与联系人现在的一致才能撤销',
  old_status        VARCHAR(16)     NOT NULL COMMENT '更正前的状态 UNVERIFIED / ACTIVE；ACTIVE 才通知旧地址',
  old_verified_at   DATETIME(3)     NULL,
  operator_id       BIGINT          NOT NULL COMMENT '更正的员工',
  notified_at       DATETIME(3)     NULL COMMENT '旧地址的通知已发出',
  reverted_at       DATETIME(3)     NULL,
  reverted_by       BIGINT          NULL,
  created_at        DATETIME(3)     NOT NULL,
  PRIMARY KEY (id),
  KEY idx_b2b_contact_email_change (contact_id, created_at),
  KEY idx_b2b_contact_email_change_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 联系人邮箱更正记录（短留存）';
