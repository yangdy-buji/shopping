-- 归属：channel-open（外部客服工具通用适配，用户决定 #3；变更 iteration-3 #20）。
-- open_webhook_inbox：外部客服工具 webhook 验签后落库，(provider, channel_event_id) 唯一，重复投递返回 DUPLICATE；原文可能含客户邮箱，AES-GCM 密文保存。
-- support_tool_call_log：出站调用记录（桩实现只记录、不访问外部；真实适配器也记一行便于排障）。fields 只放工单号、订单号、状态等非个人信息。

CREATE TABLE open_webhook_inbox (
  id               BIGINT        NOT NULL PRIMARY KEY,
  provider         VARCHAR(16)   NOT NULL,
  channel_event_id VARCHAR(128)  NOT NULL,
  event_type       VARCHAR(32)   NOT NULL COMMENT 'TICKET_CREATED / MESSAGE_CREATED / TICKET_CLOSED / 其他原始类型',
  payload_enc      MEDIUMTEXT    NOT NULL COMMENT '原始请求体密文',
  status           VARCHAR(16)   NOT NULL COMMENT 'PUBLISHED / IGNORED',
  received_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_provider_event (provider, channel_event_id),
  KEY idx_received (received_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '外部客服工具 webhook 收件箱';

CREATE TABLE support_tool_call_log (
  id          BIGINT        NOT NULL PRIMARY KEY,
  provider    VARCHAR(16)   NOT NULL,
  operation   VARCHAR(32)   NOT NULL COMMENT 'UPDATE_FIELDS / FETCH_TICKET / DELETE_CONVERSATION / VERIFY_SIDEBAR',
  ticket_id   VARCHAR(64)   NOT NULL DEFAULT '',
  fields      JSON          NULL     COMMENT '回写字段（工单号、订单号、状态），不含个人信息',
  result      VARCHAR(16)   NOT NULL COMMENT 'OK / REJECTED / STUBBED',
  created_at  DATETIME(3)   NOT NULL,
  KEY idx_ticket (provider, ticket_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '外部客服工具出站调用记录';
