-- 归属：cs。小功能收尾 F2（变更 iteration-5 #491–#493）：坐席在线状态、队列成员技能、高峰档。
CREATE TABLE cs_agent_presence (
  staff_id           BIGINT       NOT NULL PRIMARY KEY,
  status             VARCHAR(16)  NOT NULL COMMENT 'ONLINE / AWAY / OFFLINE',
  last_heartbeat_at  DATETIME(3)  NOT NULL COMMENT '工作台心跳；在线 = ONLINE 且心跳在窗口内，读时判定',
  updated_at         DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '坐席在线状态（只有平台工作台，外部客服工具的会话状态不在这里）';

ALTER TABLE cs_queue_member
  ADD COLUMN skills JSON NULL COMMENT '能处理的工单类型（CaseType）；为空表示全部' AFTER last_assigned_at;
