-- 归属：config。定时任务大盘与手动执行（管理后台 #16，变更 iteration-5 #240–#242）。
-- 任务 bean 只在 worker 角色存在、心跳指标在 worker 进程内存：web 只能经这两张表读状态与登记手动执行。
CREATE TABLE job_status (
  job                  VARCHAR(96)  NOT NULL PRIMARY KEY COMMENT '任务名 = 调度锁名',
  schedule             VARCHAR(128) NOT NULL DEFAULT '' COMMENT 'cron 表达式或固定间隔（展示用）',
  period_seconds       BIGINT       NOT NULL DEFAULT 0 COMMENT '相邻两次调度的最大间隔；超过 3 个周期未成功判为超期（与心跳告警同口径）',
  manual_allowed       TINYINT      NOT NULL DEFAULT 0 COMMENT '白名单（代码维护），worker 启动时写入',
  active               TINYINT      NOT NULL DEFAULT 1 COMMENT '最近一次 worker 启动时仍存在',
  last_started_at      DATETIME(3)  NULL,
  last_finished_at     DATETIME(3)  NULL,
  last_duration_ms     BIGINT       NULL,
  last_result          VARCHAR(16)  NULL COMMENT 'SUCCEEDED / FAILED',
  last_error           VARCHAR(255) NULL COMMENT '只记异常类名，不记消息（消息可能含个人信息）',
  last_success_at      DATETIME(3)  NULL,
  consecutive_failures INT          NOT NULL DEFAULT 0,
  stat_day             DATE         NULL COMMENT '当日计数所属业务日（America/Los_Angeles）',
  success_today        INT          NOT NULL DEFAULT 0,
  failure_today        INT          NOT NULL DEFAULT 0,
  max_duration_today_ms BIGINT      NOT NULL DEFAULT 0,
  registered_at        DATETIME(3)  NOT NULL COMMENT '开始跟踪时间（从未成功时超期判定的起点）',
  updated_at           DATETIME(3)  NOT NULL
) COMMENT '定时任务最近状态：每个任务一行，每次运行结束后更新';

CREATE TABLE job_run (
  id            BIGINT       NOT NULL PRIMARY KEY,
  job           VARCHAR(96)  NOT NULL,
  trigger_type  VARCHAR(16)  NOT NULL COMMENT 'MANUAL（手动执行）/ SCHEDULED（只记失败的调度）',
  status        VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED / SKIPPED（锁被占用）/ EXPIRED（worker 未认领）',
  requested_by  BIGINT       NULL COMMENT '手动执行的员工',
  reason        VARCHAR(255) NULL,
  requested_at  DATETIME(3)  NOT NULL,
  started_at    DATETIME(3)  NULL,
  finished_at   DATETIME(3)  NULL,
  duration_ms   BIGINT       NULL,
  error         VARCHAR(255) NULL COMMENT '只记异常类名或原因码',
  KEY idx_job (job, requested_at),
  KEY idx_status (status, requested_at)
) COMMENT '定时任务运行记录：只记手动执行与失败的调度（每分钟的成功运行不入此表），保留 90 天';
