-- 归属：infra（事件发布登记的死信，变更 iteration-5 #822）。
-- 补投到 shop.events.resubmit-give-up-attempts 次仍未完成的登记从 EVENT_PUBLICATION 移到这里（同一事务插入并删除），不再自动重试；
-- 运营在后台“定时任务 / 事件死信”排查监听器后手动重投：放回 EVENT_PUBLICATION（尝试次数清零），本表的行保留作痕迹
-- （requeued_at 非空 = 已重投，requeued_count 累计重投次数）；再次被放弃时更新同一行（dead_at 刷新、requeued_at 置空）。
-- 前 9 列与 EVENT_PUBLICATION 现在的定义一致（原样复制，TIMESTAMP(6)；serialized_event 是 MEDIUMTEXT，见 V202612086001：
-- 多行订单的事件超过 4000 字符，窄了会移不进来并卡住整批）；本表自己的时间列按平台约定 DATETIME(3) UTC。
-- 表名小写：这是平台自己的表，只有平台的 SQL 访问（Spring Modulith 不读写它）。
CREATE TABLE event_publication_dead (
  id                     VARCHAR(36)   NOT NULL,
  listener_id            VARCHAR(512)  NOT NULL,
  event_type             VARCHAR(512)  NOT NULL,
  serialized_event       MEDIUMTEXT    NOT NULL,
  publication_date       TIMESTAMP(6)  NOT NULL,
  completion_date        TIMESTAMP(6)  NULL DEFAULT NULL,
  status                 VARCHAR(20)   NULL,
  completion_attempts    INT           NULL,
  last_resubmission_date TIMESTAMP(6)  NULL DEFAULT NULL,
  dead_at                DATETIME(3)   NOT NULL COMMENT '被放弃的时间（UTC）',
  requeued_count         INT           NOT NULL DEFAULT 0 COMMENT '被手动重投过几次',
  requeued_at            DATETIME(3)   NULL COMMENT '最近一次重投时间（UTC）；空 = 待处理，非空 = 已放回登记表',
  PRIMARY KEY (id),
  KEY idx_dead_at (dead_at),
  KEY idx_requeued_at (requeued_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '事件发布登记死信（被放弃的事件）';
