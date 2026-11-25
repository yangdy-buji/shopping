-- 归属：chat。B2B 贸易站步 3（设计 22-B2B 贸易站 §6）：访客与坐席的聊天会话、消息、会话事件、总结、坐席在线状态与设置。
--   chat_visitor：匿名访客；只存 Cookie 令牌的 HMAC，90 天滑动过期。登录后绑定采购商联系人（contact_id 指 b2b 的联系人，不建外键）。
--   chat_session：会话。写消息先锁本行再取 last_seq + 1，所以 seq 顺序等于提交顺序，断线补齐不会漏。
--   chat_message：原文、译文密文（SecretCipher）；masked_text 是掩码文，搜索与后台列表只用它。SYSTEM 消息只存 system_code，文案按会话语言渲染。
--   chat_event：状态与处理留痕，不含消息内容与联系方式。chat_summary：会话总结版本（步 4 写）。
-- 截止时间（等待坐席、买家未获回复、闲置）以本表字段为准，扫表加读时判定。时间一律 UTC DATETIME(3)；id 为雪花 id。
CREATE TABLE chat_visitor (
  id            BIGINT       NOT NULL COMMENT '雪花 id',
  token_hash    CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '访客令牌的 HMAC-SHA256',
  contact_id    BIGINT       NULL COMMENT '登录后绑定的采购商联系人 id',
  expires_at    DATETIME(3)  NOT NULL,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_visitor_token (token_hash),
  KEY idx_chat_visitor_contact (contact_id),
  KEY idx_chat_visitor_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天访客';

CREATE TABLE chat_contact_lock (
  contact_id   BIGINT       NOT NULL COMMENT '采购商联系人 id',
  created_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (contact_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '联系人建会话的锁行：已登录而没有访客凭证的并发建会话靠它串行';

CREATE TABLE chat_session (
  id                  BIGINT       NOT NULL COMMENT '雪花 id',
  biz_code            VARCHAR(64)  NOT NULL COMMENT '业务身份',
  visitor_id          BIGINT       NULL COMMENT 'chat_visitor.id；匿名化后为 NULL',
  contact_id          BIGINT       NULL COMMENT '已登录的采购商联系人 id；未登录为 NULL',
  status              VARCHAR(20)  NOT NULL COMMENT 'NEW / WAITING_HUMAN / HUMAN_ACTIVE / AI_ACTIVE / MESSAGE_ONLY / CLOSED',
  language            VARCHAR(8)   NOT NULL COMMENT '买家页面语言 en / zh',
  page                VARCHAR(300) NULL COMMENT '买家所在页面路径（不含查询串）',
  listing_slug        VARCHAR(96)  NULL COMMENT '当前商品',
  list_slugs          JSON         NULL COMMENT '选品清单',
  agent_id            BIGINT       NULL COMMENT '当前接待的员工 id',
  agent_name          VARCHAR(80)  NULL COMMENT '接待员工对买家显示的名字（接起时的快照）',
  last_seq            INT          NOT NULL DEFAULT 0 COMMENT '最后一条消息的序号',
  buyer_msg_count     INT          NOT NULL DEFAULT 0 COMMENT '买家消息数（轮次）',
  last_buyer_seq      INT          NOT NULL DEFAULT 0,
  last_agent_seq      INT          NOT NULL DEFAULT 0,
  last_reply_seq      INT          NOT NULL DEFAULT 0 COMMENT '最后一条坐席或 AI 消息的序号',
  last_buyer_at       DATETIME(3)  NULL,
  last_agent_at       DATETIME(3)  NULL,
  last_activity_at    DATETIME(3)  NOT NULL COMMENT '最后一次往来；闲置与留存按它算',
  activity_on         DATE         NULL COMMENT '最近一次发“会话有往来”事件的 UTC 日（每日最多一次）',
  unanswered_since    DATETIME(3)  NULL COMMENT '人工会话里最早一条还没回复的买家消息时间',
  wait_deadline_at    DATETIME(3)  NULL COMMENT '等待坐席的截止时间',
  auto_hold_until     DATETIME(3)  NULL COMMENT '转人工超时后，这之前不再自动转人工',
  unresolved_count    INT          NOT NULL DEFAULT 0 COMMENT '买家连续表示没解决的次数',
  handoff_round       INT          NULL COMMENT '最近一次转人工时的买家消息数；没有新消息就不重复提示',
  card_round          INT          NULL COMMENT '最近一次弹联系方式卡片时的买家消息数',
  contact_submitted   TINYINT      NOT NULL DEFAULT 0,
  linked_contact_id   BIGINT       NULL COMMENT '由本会话提交过询盘的联系人 id；不止一人为 0；没有为 NULL',
  opportunity_no      VARCHAR(32)  NULL COMMENT '由本会话生成的商机号',
  needs_followup      TINYINT      NOT NULL DEFAULT 0,
  followup_reason     VARCHAR(32)  NULL COMMENT 'MESSAGE_LEFT / UNANSWERED / CONTACT_SUBMITTED',
  followup_at         DATETIME(3)  NULL,
  followup_mail_due   DATETIME(3)  NULL COMMENT '需要发“留言待处理”邮件的时间；发出或处理后为 NULL',
  followup_mailed_at  DATETIME(3)  NULL COMMENT '上次发“留言待处理”邮件的时间（去重）',
  buyer_seen_at       DATETIME(3)  NULL COMMENT '买家最后一次在线（SSE 连接或 GET messages）；还没有为 NULL',
  buyer_seen_seq      INT          NOT NULL DEFAULT 0 COMMENT '已推送给买家的最大序号',
  offline_mail_seq    INT          NOT NULL DEFAULT 0 COMMENT '离线邮件已覆盖到的坐席消息序号',
  offline_mailed_at   DATETIME(3)  NULL,
  closed_at           DATETIME(3)  NULL,
  close_reason        VARCHAR(20)  NULL COMMENT 'BUYER / AGENT / IDLE / PRIVACY',
  reopen_until        DATETIME(3)  NULL,
  anonymized_at       DATETIME(3)  NULL,
  version             INT          NOT NULL DEFAULT 0,
  created_at          DATETIME(3)  NOT NULL,
  updated_at          DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  KEY idx_chat_session_visitor (visitor_id, status),
  KEY idx_chat_session_contact (contact_id, status),
  KEY idx_chat_session_status (status, last_activity_at),
  KEY idx_chat_session_agent (agent_id, status),
  KEY idx_chat_session_followup (needs_followup, followup_at),
  KEY idx_chat_session_followup_mail (followup_mail_due),
  KEY idx_chat_session_opportunity (opportunity_no),
  KEY idx_chat_session_agent_at (last_agent_at),
  KEY idx_chat_session_retention (anonymized_at, last_activity_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天会话';

CREATE TABLE chat_message (
  id                   BIGINT       NOT NULL COMMENT '雪花 id',
  session_id           BIGINT       NOT NULL,
  seq                  INT          NOT NULL COMMENT '会话内递增序号，从 1 起',
  sender               VARCHAR(8)   NOT NULL COMMENT 'BUYER / AI / AGENT / SYSTEM',
  system_code          VARCHAR(32)  NULL COMMENT 'SYSTEM 消息的代码；其他为 NULL',
  agent_id             BIGINT       NULL COMMENT 'AGENT 消息的员工 id',
  client_message_id    VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '客户端消息号（幂等）；AI 与 SYSTEM 为 NULL',
  language             VARCHAR(8)   NOT NULL COMMENT '消息语言 en / zh',
  text_cipher          MEDIUMBLOB   NULL COMMENT '正文密文；SYSTEM 与匿名化后为 NULL',
  masked_text          TEXT         NULL COMMENT '掩码文（邮箱、电话、卡号），搜索用',
  translations_cipher  MEDIUMBLOB   NULL COMMENT '译文 JSON {en, zh} 密文（步 4）',
  original_cipher      MEDIUMBLOB   NULL COMMENT 'AI 以其他语言回答时的英文原文密文（步 4）',
  citations            JSON         NULL COMMENT 'AI 引用 [{refNo, slug, title}]（步 4）',
  created_at           DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_message_seq (session_id, seq),
  UNIQUE KEY uk_chat_message_client (session_id, sender, client_message_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天消息';

CREATE TABLE chat_event (
  id           BIGINT       NOT NULL COMMENT '雪花 id',
  session_id   BIGINT       NOT NULL,
  type         VARCHAR(20)  NOT NULL COMMENT 'STATUS / TRANSFER / FOLLOWUP / CONTACT / ANONYMIZED',
  from_status  VARCHAR(20)  NULL,
  to_status    VARCHAR(20)  NULL,
  reason       VARCHAR(40)  NULL,
  actor_type   VARCHAR(8)   NOT NULL COMMENT 'BUYER / AI / AGENT / SYSTEM',
  actor_id     BIGINT       NULL COMMENT '员工 id；其他为 NULL',
  created_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  KEY idx_chat_event_session (session_id, created_at),
  KEY idx_chat_event_actor (actor_type, actor_id, session_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天会话事件';

CREATE TABLE chat_summary (
  id              BIGINT       NOT NULL COMMENT '雪花 id',
  session_id      BIGINT       NOT NULL,
  version_no      INT          NOT NULL,
  upto_seq        INT          NOT NULL COMMENT '总结覆盖到的消息序号',
  content_cipher  MEDIUMBLOB   NULL COMMENT '结构化总结 JSON 密文；匿名化后为 NULL',
  created_at      DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_summary_version (session_id, version_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天会话总结（AI 生成，以原文为准）';

CREATE TABLE chat_agent_presence (
  agent_id      BIGINT       NOT NULL COMMENT '员工 id',
  status        VARCHAR(8)   NOT NULL COMMENT 'ONLINE / AWAY / OFFLINE（员工手动切换）',
  heartbeat_at  DATETIME(3)  NOT NULL COMMENT '后台页面最近一次心跳；超时按 OFFLINE',
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (agent_id),
  KEY idx_chat_agent_presence_status (status, heartbeat_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天坐席在线状态';

CREATE TABLE chat_setting (
  id              TINYINT      NOT NULL COMMENT '固定 1',
  business_hours  JSON         NULL COMMENT '{timezone, days:[{day,open,close}], holidays:[yyyy-MM-dd]}；未配置为 NULL（不展示）',
  version         INT          NOT NULL DEFAULT 0,
  updated_by      BIGINT       NOT NULL DEFAULT 0,
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '聊天设置';

INSERT INTO chat_setting (id, business_hours, version, updated_by, created_at, updated_at)
VALUES (1, NULL, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
