-- 归属：user（用户“风控”；系统交互 §5：用户订阅 DisputeOpened / EarlyFraudWarningReceived 做风控打标；变更 iteration-4 #133）。
-- 参考 Stripe Radar：有拒付 / 早期欺诈预警历史的账号提高付款风险分。按账号记，每个父单每类事件一条（同一笔交易的预警与拒付按较重者计分）；
-- 读时判定（sys_config risk.chargeback.*：权重、窗口、CHALLENGE / BLOCK 分数线），只参与付款确认（CONFIRM_PAYMENT）判定。
CREATE TABLE chargeback_risk_event (
  id               BIGINT       NOT NULL PRIMARY KEY,
  user_id          BIGINT       NOT NULL,
  kind             VARCHAR(16)  NOT NULL COMMENT 'DISPUTE（正式拒付开立）/ EFW（早期欺诈预警）',
  ref_no           VARCHAR(64)  NOT NULL COMMENT '拒付号 / 渠道预警号',
  parent_order_no  VARCHAR(32)  NULL COMMENT '父单号（同一父单按较重者计分）',
  occurred_at      DATETIME(3)  NOT NULL,
  created_at       DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_kind_ref (kind, ref_no),
  KEY idx_user_time (user_id, occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '拒付 / 早期欺诈预警风险流水（按账号，付款风控加分）';
