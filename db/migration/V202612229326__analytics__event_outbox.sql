-- 归属：analytics。平台 SPI 计划 K2（设计变更 platform-spi #429–#439）：漏斗事件发件箱。
-- 服务端事件（领域事件监听与 web-buyer 记录）先写本表，worker 任务 analytics.event-forward 再经分析接入包（PostHog）转发；
-- 外部调用不在业务事务内，分析服务不可用时交易不受影响。属性只有白名单内的值（EventPropertyGuard），不含个人信息。
CREATE TABLE ana_event_outbox (
  id              BIGINT       NOT NULL COMMENT '雪花 id',
  event_id        CHAR(36)     NOT NULL COMMENT '事件 UUID（由来源事件 id + 事件名确定，重放不重复；发给分析服务作去重键）',
  name            VARCHAR(64)  NOT NULL COMMENT '事件名（FunnelEvents 白名单）或 $identify',
  distinct_id     VARCHAR(64)  NOT NULL COMMENT 'u_<用户 id> 或匿名访客 id（yy_aid）',
  anon_id         VARCHAR(40)  NULL     COMMENT '匿名访客 id（同意判定用）',
  user_id         BIGINT       NULL     COMMENT '用户 id（同意判定用）',
  biz_no          VARCHAR(64)  NULL     COMMENT '关联单号（子单号 / 父单号），转发时补属性与算履约时长用',
  properties      JSON         NOT NULL COMMENT '已清洗的属性',
  occurred_at     DATETIME(3)  NOT NULL,
  status          VARCHAR(16)  NOT NULL COMMENT 'PENDING / SENT / DROPPED',
  attempts        INT          NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(3)  NOT NULL,
  first_failed_at DATETIME(3)  NULL     COMMENT '本轮连续失败的起点（连续 24 小时失败置 DROPPED）',
  last_error      VARCHAR(255) NULL     COMMENT '错误分类与提供方状态，不含事件内容',
  sent_at         DATETIME(3)  NULL,
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_ana_event_outbox_event (event_id),
  KEY idx_ana_event_outbox_due (status, next_attempt_at),
  KEY idx_ana_event_outbox_biz (biz_no, name),
  KEY idx_ana_event_outbox_user (user_id, name),
  KEY idx_ana_event_outbox_updated (status, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '漏斗事件发件箱（平台 SPI K2）';
