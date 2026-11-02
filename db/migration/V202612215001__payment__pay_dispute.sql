-- 归属：payment（支付“详细设计：表结构”pay_dispute；迭代 3 #34 推迟到迭代 4，变更 iteration-4 #40–#44）。
-- pay_dispute 按设计建表，追加 channel_status（渠道状态原文）、inquiry（发卡行问询，不扣款不发事件）、accept_requested_at（接受拒付发起、待复核）。
-- pay_dispute_evidence：证据提交记录（设计只有 evidence_draft / evidence_submitted_at 两列；每次暂存或提交一条，只追加，变更 #43）。
-- pay_fraud_warning：早期欺诈预警记录（设计未建表，按预警号去重并供后台查看，变更 #44）。

CREATE TABLE pay_dispute (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  dispute_no            VARCHAR(32)   NOT NULL,
  pay_no                VARCHAR(32)   NOT NULL,
  txn_no                VARCHAR(32)   NOT NULL,
  parent_order_no       VARCHAR(32)   NOT NULL,
  provider              VARCHAR(32)   NOT NULL,
  channel_dispute_id    VARCHAR(128)  NOT NULL,
  channel_charge_id     VARCHAR(128)  NULL,
  amount                DECIMAL(18,2) NOT NULL,
  currency              CHAR(3)       NOT NULL DEFAULT 'USD',
  reason                VARCHAR(64)   NULL     COMMENT '渠道拒付原因，如 fraudulent / product_not_received',
  status                VARCHAR(16)   NOT NULL COMMENT 'OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED / INQUIRY_CLOSED（问询关闭，变更 #41）',
  channel_status        VARCHAR(32)   NULL     COMMENT '渠道状态原文（Stripe needs_response / under_review / won / lost / warning_* …）',
  inquiry               TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 发卡行问询（warning_*），未扣款、不暂停退款、不发事件',
  evidence_due_by       DATETIME(3)   NULL,
  evidence_draft        JSON          NULL     COMMENT '证据草稿（运营录入 + 支付侧已知信息）',
  evidence_submitted_at DATETIME(3)   NULL,
  assignee_id           BIGINT        NULL,
  accepted_by           BIGINT        NULL     COMMENT '发起接受拒付的人',
  accept_requested_at   DATETIME(3)   NULL,
  accept_approved_by    BIGINT        NULL     COMMENT '接受拒付的复核人，须与 accepted_by 不同',
  remark                VARCHAR(1000) NULL,
  opened_at             DATETIME(3)   NOT NULL,
  closed_at             DATETIME(3)   NULL,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  version               INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispute_no (dispute_no),
  UNIQUE KEY uk_channel_dispute (provider, channel_dispute_id),
  KEY idx_pay_no (pay_no),
  KEY idx_txn_no (txn_no),
  KEY idx_status_due (status, evidence_due_by)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '拒付（chargeback）';

CREATE TABLE pay_dispute_evidence (
  id            BIGINT        NOT NULL PRIMARY KEY,
  submission_no VARCHAR(32)   NOT NULL COMMENT '亦作渠道请求的 Idempotency-Key',
  dispute_no    VARCHAR(32)   NOT NULL,
  action        VARCHAR(16)   NOT NULL COMMENT 'SAVE（暂存到渠道）/ SUBMIT（提交发卡行）',
  fields        JSON          NOT NULL COMMENT '提交的证据字段（可能含收件人姓名地址：只在后台详情展示，不进日志与事件）',
  status        VARCHAR(16)   NOT NULL COMMENT 'SENT / FAILED',
  channel_status VARCHAR(32)  NULL     COMMENT '提交后渠道返回的拒付状态',
  fail_code     VARCHAR(64)   NULL,
  operator_id   BIGINT        NOT NULL,
  created_at    DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_submission_no (submission_no),
  KEY idx_dispute (dispute_no, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '拒付证据提交记录（只追加）';

CREATE TABLE pay_fraud_warning (
  id                 BIGINT       NOT NULL PRIMARY KEY,
  provider           VARCHAR(32)  NOT NULL,
  channel_warning_id VARCHAR(128) NOT NULL,
  pay_no             VARCHAR(32)  NOT NULL,
  txn_no             VARCHAR(32)  NOT NULL,
  parent_order_no    VARCHAR(32)  NOT NULL,
  fraud_type         VARCHAR(64)  NULL,
  received_at        DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_channel_warning (provider, channel_warning_id),
  KEY idx_pay_no (pay_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '早期欺诈预警（按预警号去重）';
