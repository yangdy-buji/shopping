-- 归属：cs。功能收尾 C（变更 iteration-5 #362–#365）：工单超时升级、服务时间计时、自动分派。
ALTER TABLE cs_case
  ADD COLUMN sla_escalated_at DATETIME(3) NULL COMMENT '最近一次升级或检查时间，决定下一级何时触发' AFTER escalation_level;

CREATE TABLE cs_queue_member (
  queue_code        VARCHAR(32)  NOT NULL,
  staff_id          BIGINT       NOT NULL,
  last_assigned_at  DATETIME(3)  NULL,
  created_by        BIGINT       NOT NULL,
  created_at        DATETIME(3)  NOT NULL,
  PRIMARY KEY (queue_code, staff_id),
  KEY idx_staff (staff_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '自动分派的队列成员';

-- 设计 §6：在线聊天 P3 的 10 分钟“服务时间内”计时
UPDATE sla_policy SET business_hours_only = 1, updated_at = UTC_TIMESTAMP(3)
 WHERE queue_code = 'GENERAL' AND priority = 'P3' AND channel = 'CHAT';
