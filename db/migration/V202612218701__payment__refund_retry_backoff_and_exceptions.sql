-- review 跟进 B 资金正确性（变更 iteration-4 #183–#185）：
-- 1) 退款渠道不可用 / 限流 / 鉴权失败的自动重发加上限与指数退避（refund_attempt.retry_count、next_retry_at）；
-- 2) 退款异常待办 pay_refund_exception：成功后渠道又报失败、自动重发超限、渠道报“已全额退款”三类转人工，后台“支付与退款 · 退款异常”处理。
-- 只追加列与新表（前向兼容）。
ALTER TABLE refund_attempt
  ADD COLUMN retry_count   INT         NOT NULL DEFAULT 0 COMMENT '渠道暂不可用（5xx / 超时 / 限流 / 鉴权失败）后的自动重发次数',
  ADD COLUMN next_retry_at DATETIME(3) NULL COMMENT '下次自动重发时间（指数退避），空 = 按兜底任务阈值';

CREATE TABLE pay_refund_exception (
  id           BIGINT        NOT NULL PRIMARY KEY,
  refund_no    VARCHAR(32)   NOT NULL,
  attempt_no   VARCHAR(32)   NULL COMMENT '触发异常的退款尝试',
  type         VARCHAR(32)   NOT NULL COMMENT 'FAILED_AFTER_SUCCEEDED / RETRY_EXHAUSTED / CHANNEL_ALREADY_REFUNDED',
  fail_code    VARCHAR(64)   NULL COMMENT '渠道失败码或内部错误码',
  amount       DECIMAL(18,2) NOT NULL,
  currency     CHAR(3)       NOT NULL DEFAULT 'USD',
  status       VARCHAR(16)   NOT NULL COMMENT 'OPEN / RESOLVED',
  resolution   VARCHAR(24)   NULL COMMENT 'ACKNOWLEDGE / RESUBMIT / MARK_SUCCEEDED / MARK_FAILED / AUTO（渠道结果到达自动关闭）',
  remark       VARCHAR(500)  NULL,
  resolved_by  BIGINT        NULL,
  resolved_at  DATETIME(3)   NULL,
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  version      INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_refund_type (refund_no, type),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '退款异常待办（转人工）';
