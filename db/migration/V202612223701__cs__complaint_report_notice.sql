-- 归属：cs。迭代 5 切片 5D 投诉与举报（设计“客服（咨询、投诉与纠纷）”§2、§3.2、§3.3；推后记录 iteration-3 #121）。
-- 建投诉明细 complaint 与举报 / 侵权通知 report_notice；补 REPORT、IP_NOTICE 队列与 §6 处理时限。
-- 偏差（iteration-5 #80–#99）：
--   complaint 追加 ruling_request_id（裁决幂等键）；
--   report_notice 追加 description（举报说明）、taken_down_offer_ids（本通知实际下架的 offer，恢复只解封这些，#84）、
--   counter_contact_cipher（反通知方联系方式 AES-GCM 密文，counter_notice 只存声明与签名，#85）、
--   review_reason / reviewed_by / reviewed_at（完整性判定）、decision_reason / decided_by / decided_at（恢复或维持）、
--   restore_reminded_at（等待期届满提醒只发一次）。
-- id 段：sla_policy 2901–2909（切片 5D）。

CREATE TABLE complaint (
  case_no             VARCHAR(32)    NOT NULL PRIMARY KEY,
  target_type         VARCHAR(16)    NOT NULL COMMENT 'SELLER / OFFER / DELIVERY',
  reason_code         VARCHAR(32)    NOT NULL COMMENT 'QUALITY / COUNTERFEIT / NOT_AS_DESCRIBED / DELIVERY / SERVICE_ATTITUDE / SAFETY / OTHER',
  description         VARCHAR(2000)  NOT NULL,
  evidence            JSON           NULL     COMMENT '[fileKey]，cs/complaint/{buyerId}/ 前缀，私有对象短时签名访问',
  seller_reply_due_at DATETIME(3)    NULL     COMMENT '二期：商家答复截止（默认 48 小时）',
  seller_reply        VARCHAR(2000)  NULL,
  seller_replied_at   DATETIME(3)    NULL,
  ruling              VARCHAR(24)    NULL     COMMENT 'SUPPORT_COMPLAINANT / REJECT',
  ruling_reason       VARCHAR(2000)  NULL     COMMENT '双方可见',
  dispositions        JSON           NULL     COMMENT '[{type: COMPENSATION / TAKEDOWN / WARNING / PENALTY_SUGGESTED, refNo}]',
  ruling_request_id   VARCHAR(64)    NULL     COMMENT '裁决幂等键',
  ruled_by            BIGINT         NULL,
  ruled_at            DATETIME(3)    NULL,
  appeal_status       VARCHAR(16)    NOT NULL DEFAULT 'NONE' COMMENT '二期商家申诉：NONE / APPEALING / UPHELD / OVERTURNED',
  version             INT            NOT NULL DEFAULT 0,
  created_at          DATETIME(3)    NOT NULL,
  updated_at          DATETIME(3)    NOT NULL,
  KEY idx_reply_due (seller_reply_due_at),
  KEY idx_ruling (ruling, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '投诉明细';

CREATE TABLE report_notice (
  case_no                VARCHAR(32)      NOT NULL PRIMARY KEY,
  kind                   VARCHAR(16)      NOT NULL COMMENT 'PROHIBITED_ITEM / COUNTERFEIT / COPYRIGHT / TRADEMARK / OTHER',
  offer_ids              JSON             NOT NULL COMMENT '涉及的商家商品',
  description            VARCHAR(2000)    NULL     COMMENT '举报说明（违禁、仿冒等）',
  work_description       VARCHAR(2000)    NULL     COMMENT '侵权通知：被侵权作品或商标说明、登记号',
  infringing_urls        JSON             NULL,
  good_faith_statement   TINYINT          NOT NULL DEFAULT 0 COMMENT '侵权通知：善意声明',
  accuracy_statement     TINYINT          NOT NULL DEFAULT 0 COMMENT '侵权通知：内容准确且有权代表权利人的声明（under penalty of perjury）',
  signature              VARCHAR(128)     NULL     COMMENT '电子签名（姓名）',
  completeness           VARCHAR(16)      NOT NULL COMMENT 'COMPLETE / INCOMPLETE',
  stage                  VARCHAR(24)      NOT NULL COMMENT 'RECEIVED / TAKEN_DOWN / SELLER_NOTIFIED / COUNTER_RECEIVED / WAITING_PERIOD / RESTORED / UPHELD / REJECTED',
  review_reason          VARCHAR(500)     NULL,
  reviewed_by            BIGINT           NULL,
  reviewed_at            DATETIME(3)      NULL     COMMENT '完整性判定时间；为空表示待审核',
  taken_down_at          DATETIME(3)      NULL,
  taken_down_offer_ids   JSON             NULL     COMMENT '本通知实际下架（由在售 / 下架改为封禁）的 offer；恢复只解封这些',
  counter_notice         JSON             NULL     COMMENT '反通知要素：声明、被移除材料位置、同意管辖、签名（联系方式见 counter_contact_cipher）',
  counter_contact_cipher VARBINARY(2048)  NULL     COMMENT '反通知方姓名、邮箱、电话、地址 JSON，AES-GCM',
  counter_received_at    DATETIME(3)      NULL,
  restore_due_at         DATETIME(3)      NULL     COMMENT '反通知后等待期届满日（工作日天数见 sys_config cs.counter-notice.wait-business-days）',
  restore_reminded_at    DATETIME(3)      NULL,
  rights_holder_action   TINYINT          NOT NULL DEFAULT 0 COMMENT '1 = 权利人告知已提起诉讼，维持下架',
  decision_reason        VARCHAR(500)     NULL,
  decided_by             BIGINT           NULL,
  decided_at             DATETIME(3)      NULL,
  version                INT              NOT NULL DEFAULT 0,
  created_at             DATETIME(3)      NOT NULL,
  updated_at             DATETIME(3)      NOT NULL,
  KEY idx_restore_due (stage, restore_due_at),
  KEY idx_stage_created (stage, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '举报与侵权通知';

-- 队列：举报、侵权通知（法务）。分派方式一期手动认领。
INSERT INTO cs_queue (queue_code, name, case_types, assign_mode, business_hours, status, updated_at) VALUES
  ('REPORT', '举报', JSON_ARRAY('REPORT'), 'MANUAL', JSON_OBJECT(), 'ACTIVE', UTC_TIMESTAMP(3)),
  ('IP_NOTICE', '侵权通知（法务）', JSON_ARRAY('IP_NOTICE'), 'MANUAL', JSON_OBJECT(), 'ACTIVE', UTC_TIMESTAMP(3));

-- 处理时限（设计 §6，按自然时间）：投诉 P1 / P2 补齐；举报 48 小时首次响应、5 天解决；侵权通知 2 天内下架或驳回，解决按等待期上限 30 天。
INSERT INTO sla_policy (id, queue_code, priority, channel, first_response_minutes, resolve_minutes, business_hours_only, escalation, status, updated_at) VALUES
  (2901, 'COMPLAINT', 'P1', '*', 60, 1440, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_MANAGER')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2902, 'COMPLAINT', 'P2', '*', 720, 4320, 0,
   JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD'), JSON_OBJECT('level', 2, 'notifyRole', 'CS_MANAGER')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2903, 'REPORT', 'P3', '*', 2880, 7200, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2904, 'REPORT', 'P2', '*', 720, 4320, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'CS_LEAD')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2905, 'IP_NOTICE', 'P2', '*', 2880, 43200, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'LEGAL')), 'ACTIVE', UTC_TIMESTAMP(3)),
  (2906, 'IP_NOTICE', 'P3', '*', 2880, 43200, 0, JSON_ARRAY(JSON_OBJECT('level', 1, 'notifyRole', 'LEGAL')), 'ACTIVE', UTC_TIMESTAMP(3));
