-- 归属：cs。迭代 3 切片 5 客服（设计“客服（咨询、投诉与纠纷）”§2；用户决定 #3：站内工单、赔付审批、侧栏只读接口的通用适配）。
-- 本迭代只建工单基础：cs_case、时间线、外部会话绑定、站外联系方式、赔付单与审批阈值、队列与处理时限策略。
-- 投诉明细（complaint）与举报 / 侵权通知（report_notice）随迭代 5 的投诉与举报受理建（变更 iteration-3 #121）。
-- 偏差（#122–#124）：cs_case 增加 resolution_summary / satisfaction_comment / satisfaction_at；cs_case_event 增加 request_id（买家回复、撤回幂等）；
-- compensation_order 增加 approval_comment（审批或驳回意见）。

CREATE TABLE cs_case (
  id                     BIGINT        NOT NULL PRIMARY KEY,
  case_no                VARCHAR(32)   NOT NULL COMMENT '客服工单号，CS + 雪花 id',
  request_id             VARCHAR(64)   NOT NULL COMMENT '幂等键：端上 requestId；系统来源为 source_type:source_no；外部会话为 provider:ticketId',
  type                   VARCHAR(16)   NOT NULL COMMENT 'INQUIRY / COMPLAINT / REPORT / IP_NOTICE / DISPUTE_LINK',
  sub_type               VARCHAR(32)   NOT NULL DEFAULT '' COMMENT 'PRE_SALE / ORDER_STATUS / AFTERSALE / ACCOUNT / OTHER …',
  channel                VARCHAR(16)   NOT NULL COMMENT 'WEB / EMAIL / CHAT / PHONE / SYSTEM',
  source_type            VARCHAR(24)   NOT NULL DEFAULT '' COMMENT 'SYSTEM 来源：AFTERSALE_ESCALATION / AFTERSALE_TRANSFER / RETURN_IN_TRANSIT / INTERCEPT_FAILED / NOT_RECEIVED_REVIEW；外部工具为 provider',
  source_no              VARCHAR(64)   NOT NULL DEFAULT '',
  requester_type         VARCHAR(16)   NOT NULL COMMENT 'BUYER / SELLER / RIGHTS_HOLDER / GUEST',
  requester_id           BIGINT        NOT NULL DEFAULT 0 COMMENT '买家或商家 ID；权利人与访客为 0，联系方式加密存 cs_contact',
  parent_order_no        VARCHAR(32)   NOT NULL DEFAULT '',
  order_no               VARCHAR(32)   NOT NULL DEFAULT '',
  aftersale_no           VARCHAR(32)   NOT NULL DEFAULT '',
  offer_id               BIGINT        NOT NULL DEFAULT 0,
  seller_id              BIGINT        NOT NULL DEFAULT 0 COMMENT '涉及的商家；一期多为 1（自营）',
  priority               VARCHAR(4)    NOT NULL DEFAULT 'P3' COMMENT 'P1 / P2 / P3 / P4',
  queue_code             VARCHAR(32)   NOT NULL,
  status                 VARCHAR(16)   NOT NULL COMMENT 'NEW / ASSIGNED / WAIT_REQUESTER / WAIT_SELLER / WAIT_INTERNAL / RESOLVED / CLOSED / REOPENED',
  assignee_id            BIGINT        NULL,
  subject                VARCHAR(255)  NOT NULL,
  sla_first_response_at  DATETIME(3)   NULL     COMMENT '首次响应截止；已响应后置空',
  sla_resolve_at         DATETIME(3)   NULL     COMMENT '解决截止；WAIT_REQUESTER 期间暂停，恢复时按暂停时长顺延',
  sla_paused_at          DATETIME(3)   NULL,
  first_responded_at     DATETIME(3)   NULL,
  resolved_at            DATETIME(3)   NULL,
  resolution_code        VARCHAR(32)   NULL     COMMENT 'ANSWERED / ORDER_CHANGED / VIA_AFTERSALE / COMPENSATED / REJECTED / DUPLICATE / NO_RESPONSE / WITHDRAWN',
  resolution_summary     VARCHAR(500)  NULL     COMMENT '结案摘要（对请求方可见）',
  satisfaction           TINYINT       NULL     COMMENT '1–5，结案后请求方评价',
  satisfaction_comment   VARCHAR(500)  NULL,
  satisfaction_at        DATETIME(3)   NULL,
  reopen_count           INT           NOT NULL DEFAULT 0,
  escalation_level       TINYINT       NOT NULL DEFAULT 0 COMMENT '超时升级次数',
  legal_hold             TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 法律保留，跳过到期清理与隐私删除',
  legal_hold_reason      VARCHAR(64)   NULL,
  version                INT           NOT NULL DEFAULT 0,
  created_at             DATETIME(3)   NOT NULL,
  updated_at             DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_case_no (case_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_requester (requester_type, requester_id, created_at),
  KEY idx_order (order_no),
  KEY idx_aftersale (aftersale_no),
  KEY idx_seller_type (seller_id, type, created_at),
  KEY idx_queue_status (queue_code, status, priority, created_at),
  KEY idx_assignee_status (assignee_id, status),
  KEY idx_sla_first (status, sla_first_response_at),
  KEY idx_sla_resolve (status, sla_resolve_at),
  KEY idx_status_resolved (status, resolved_at),
  KEY idx_status_paused (status, sla_paused_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '客服工单';

-- 外部会话绑定：一个工单可绑定多个会话（如邮件转在线）
CREATE TABLE cs_external_binding (
  provider            VARCHAR(16)  NOT NULL COMMENT 'GORGIAS / ZENDESK / STUB',
  external_ticket_id  VARCHAR(64)  NOT NULL,
  case_no             VARCHAR(32)  NOT NULL,
  created_at          DATETIME(3)  NOT NULL,
  PRIMARY KEY (provider, external_ticket_id),
  KEY idx_case (case_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '外部客服会话与工单绑定';

CREATE TABLE cs_contact (
  case_no         VARCHAR(32)      NOT NULL PRIMARY KEY,
  contact_cipher  VARBINARY(2048)  NOT NULL COMMENT '权利人或访客的姓名、邮箱、电话、地址 JSON，应用层 AES-GCM 加密',
  email_hash      CHAR(64)         NOT NULL COMMENT '查重与按邮箱检索',
  created_at      DATETIME(3)      NOT NULL,
  KEY idx_email (email_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '站外请求方联系方式';

CREATE TABLE cs_case_event (
  id                BIGINT         NOT NULL PRIMARY KEY,
  case_no           VARCHAR(32)    NOT NULL,
  request_id        VARCHAR(64)    NULL     COMMENT '买家回复 / 撤回的幂等键（同一工单内唯一）',
  event_type        VARCHAR(24)    NOT NULL COMMENT 'CREATED / ASSIGNED / TRANSFERRED / STATUS_CHANGED / NOTE / REPLY / REQUESTER_REPLY / CONVERSATION_LINKED / COMPENSATION / SLA_BREACHED / REOPENED / RESOLVED / RATED / LINKED',
  from_status       VARCHAR(16)    NULL,
  to_status         VARCHAR(16)    NULL,
  actor_type        VARCHAR(16)    NOT NULL COMMENT 'BUYER / SELLER / AGENT / RIGHTS_HOLDER / SYSTEM',
  actor_id          BIGINT         NOT NULL DEFAULT 0,
  content           VARCHAR(2000)  NULL     COMMENT '备注或摘要；不存外部对话全文',
  conversation_ref  VARCHAR(128)   NULL     COMMENT '外部会话引用 provider:ticketId:messageId',
  visible_to        VARCHAR(16)    NOT NULL DEFAULT 'INTERNAL' COMMENT 'INTERNAL / REQUESTER / SELLER / ALL',
  created_at        DATETIME(3)    NOT NULL,
  KEY idx_case_time (case_no, created_at),
  UNIQUE KEY uk_case_request (case_no, request_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '工单时间线';

-- 赔付单：赔付不是退款，不受可退上限约束，不进退款账本，不原路退回
CREATE TABLE compensation_order (
  id                    BIGINT         NOT NULL PRIMARY KEY,
  compensation_no       VARCHAR(32)    NOT NULL COMMENT 'CP + 雪花 id',
  source_type           VARCHAR(24)    NOT NULL COMMENT 'AFTERSALE_ARBITRATION / COMPLAINT_RULING / PROMISE_BREACH / GOODWILL',
  source_no             VARCHAR(64)    NOT NULL COMMENT '售后单号 / 客服工单号 / 规则编码:订单号 / GOODWILL 时为请求号',
  case_no               VARCHAR(32)    NOT NULL DEFAULT '',
  aftersale_no          VARCHAR(32)    NOT NULL DEFAULT '',
  order_no              VARCHAR(32)    NOT NULL DEFAULT '',
  user_id               BIGINT         NOT NULL,
  seller_id             BIGINT         NOT NULL DEFAULT 0 COMMENT '商家承担时的扣回对象；平台承担为 0',
  bearer                VARCHAR(16)    NOT NULL COMMENT 'PLATFORM / SELLER',
  type                  VARCHAR(24)    NOT NULL COMMENT 'COUNTERFEIT_MULTIPLE / PROMISE_BREACH / GOODWILL / OTHER',
  base_amount           DECIMAL(18,2)  NULL,
  multiple              DECIMAL(5,2)   NULL,
  amount                DECIMAL(18,2)  NOT NULL,
  currency              CHAR(3)        NOT NULL DEFAULT 'USD',
  payout_method         VARCHAR(16)    NOT NULL DEFAULT 'COUPON' COMMENT 'COUPON / MANUAL_PAYOUT',
  coupon_id             BIGINT         NULL,
  payout_ref            VARCHAR(128)   NULL     COMMENT '人工打款凭证号；收款账户由财务线下核实，不入库',
  approval_level        TINYINT        NOT NULL COMMENT '1 坐席自批 / 2 组长审批 / 3 双人复核',
  status                VARCHAR(16)    NOT NULL COMMENT 'PENDING_APPROVAL / APPROVED / PAID / PENDING_PAYOUT / REJECTED / CANCELLED',
  switched_from_coupon  TINYINT        NOT NULL DEFAULT 0,
  reason                VARCHAR(500)   NOT NULL,
  approval_comment      VARCHAR(500)   NULL,
  created_by            BIGINT         NOT NULL COMMENT '系统发起为 0',
  approved_by           BIGINT         NULL,
  second_approved_by    BIGINT         NULL,
  paid_at               DATETIME(3)    NULL,
  version               INT            NOT NULL DEFAULT 0,
  created_at            DATETIME(3)    NOT NULL,
  updated_at            DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_no (compensation_no),
  UNIQUE KEY uk_source (source_type, source_no),
  KEY idx_case (case_no),
  KEY idx_user (user_id, created_at),
  KEY idx_seller (seller_id, created_at),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '赔付单';

CREATE TABLE compensation_approval_rule (
  id              BIGINT         NOT NULL PRIMARY KEY,
  type            VARCHAR(24)    NOT NULL,
  bearer          VARCHAR(16)    NOT NULL,
  max_amount      DECIMAL(18,2)  NOT NULL COMMENT '本级上限（含）',
  approval_level  TINYINT        NOT NULL,
  approver_role   VARCHAR(32)    NOT NULL COMMENT 'CS_AGENT / CS_LEAD / CS_MANAGER+FINANCE',
  status          VARCHAR(16)    NOT NULL,
  updated_by      BIGINT         NOT NULL,
  updated_at      DATETIME(3)    NOT NULL,
  KEY idx_type (type, bearer, status, max_amount)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '赔付审批阈值，修改需双人复核';

CREATE TABLE cs_queue (
  queue_code      VARCHAR(32)   NOT NULL PRIMARY KEY,
  name            VARCHAR(64)   NOT NULL,
  case_types      JSON          NOT NULL COMMENT '承接的工单类型与子类型',
  assign_mode     VARCHAR(16)   NOT NULL COMMENT 'ROUND_ROBIN / LEAST_LOAD / MANUAL',
  business_hours  JSON          NOT NULL COMMENT '按渠道的服务时间、时区与节假日表',
  status          VARCHAR(16)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '客服队列';

CREATE TABLE sla_policy (
  id                      BIGINT       NOT NULL PRIMARY KEY,
  queue_code              VARCHAR(32)  NOT NULL,
  priority                VARCHAR(4)   NOT NULL,
  channel                 VARCHAR(16)  NOT NULL DEFAULT '*' COMMENT 'CHAT / EMAIL / WEB / PHONE / SYSTEM；* 表示所有渠道',
  first_response_minutes  INT          NOT NULL,
  resolve_minutes         INT          NOT NULL,
  business_hours_only     TINYINT      NOT NULL DEFAULT 1 COMMENT '1 = 只按服务时间计时（迭代 3 未启用，按自然时间）',
  escalation              JSON         NOT NULL,
  status                  VARCHAR(16)  NOT NULL,
  updated_at              DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_queue_priority (queue_code, channel, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '处理时限策略';

-- 默认审批阈值（设计 §3.4）：安抚 ≤ $20 坐席自批、≤ $200 组长审批、> $200 双人复核；其他类型一律双人复核
INSERT INTO compensation_approval_rule (id, type, bearer, max_amount, approval_level, approver_role, status, updated_by, updated_at) VALUES
  (1, 'GOODWILL', 'PLATFORM', 20.00, 1, 'CS_AGENT', 'ACTIVE', 0, UTC_TIMESTAMP(3)),
  (2, 'GOODWILL', 'PLATFORM', 200.00, 2, 'CS_LEAD', 'ACTIVE', 0, UTC_TIMESTAMP(3)),
  (3, 'GOODWILL', 'PLATFORM', 9999999999999999.99, 3, 'CS_MANAGER+FINANCE', 'ACTIVE', 0, UTC_TIMESTAMP(3)),
  (4, 'GOODWILL', 'SELLER', 20.00, 1, 'CS_AGENT', 'ACTIVE', 0, UTC_TIMESTAMP(3)),
  (5, 'GOODWILL', 'SELLER', 200.00, 2, 'CS_LEAD', 'ACTIVE', 0, UTC_TIMESTAMP(3)),
  (6, 'GOODWILL', 'SELLER', 9999999999999999.99, 3, 'CS_MANAGER+FINANCE', 'ACTIVE', 0, UTC_TIMESTAMP(3));

-- 默认队列（分派方式一期均为手动认领；自动分派属削减线 4）
INSERT INTO cs_queue (queue_code, name, case_types, assign_mode, business_hours, status, updated_at) VALUES
  ('GENERAL', '咨询', JSON_ARRAY('INQUIRY'), 'MANUAL',
   JSON_OBJECT('CHAT', JSON_OBJECT('zone', 'America/New_York', 'open', '08:00', 'close', '20:00')), 'ACTIVE', UTC_TIMESTAMP(3)),
  ('AFTERSALE_REVIEW', '售后升级与核实', JSON_ARRAY('DISPUTE_LINK', 'INQUIRY:AFTERSALE'), 'MANUAL', JSON_OBJECT(), 'ACTIVE', UTC_TIMESTAMP(3)),
  ('COMPLAINT', '投诉', JSON_ARRAY('COMPLAINT'), 'MANUAL', JSON_OBJECT(), 'ACTIVE', UTC_TIMESTAMP(3));

-- 默认处理时限（设计 §6；按自然时间计时）
INSERT INTO sla_policy (id, queue_code, priority, channel, first_response_minutes, resolve_minutes, business_hours_only, escalation, status, updated_at) VALUES
  (1, 'GENERAL', 'P1', '*', 60, 1440, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_MANAGER')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2, 'GENERAL', 'P2', '*', 720, 4320, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (3, 'GENERAL', 'P3', '*', 1440, 4320, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (4, 'GENERAL', 'P3', 'CHAT', 10, 4320, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (5, 'AFTERSALE_REVIEW', 'P3', '*', 1440, 7200, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (6, 'AFTERSALE_REVIEW', 'P2', '*', 720, 4320, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (7, 'COMPLAINT', 'P3', '*', 1440, 7200, 0,
   JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD'), JSON_OBJECT('level', 2, 'notifyRole', 'CS_MANAGER')), 'ACTIVE', UTC_TIMESTAMP(3));
