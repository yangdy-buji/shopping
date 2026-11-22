-- 归属：supply。平台 SPI 计划 S9 索赔与资金对账（设计变更 platform-spi #904–#909；供应链页「6. 售后索赔」「7. 对账」「监控告警」）。
-- supply_claim（S6 建草稿）补提交与跟踪列；supply_wallet_txn 补索赔引用；新表 supply_recon_diff（余额流水对账差异）、supply_wallet_snapshot（余额快照）。
ALTER TABLE supply_claim
  ADD COLUMN submitted_at     DATETIME(3)  NULL COMMENT '提交给供应商的时间',
  ADD COLUMN deadline_at      DATETIME(3)  NULL COMMENT '提交截止：草稿建立时间 + sys_config supply.claim.submit-within',
  ADD COLUMN ext_status       VARCHAR(32)  NULL COMMENT '供应商原始状态码',
  ADD COLUMN ext_updated_at   DATETIME(3)  NULL COMMENT '供应商侧最后更新时间（乱序消息按它丢弃旧的）',
  ADD COLUMN last_synced_at   DATETIME(3)  NULL COMMENT '最近一次 getClaim 同步；为空 = 待同步',
  ADD COLUMN settled_at       DATETIME(3)  NULL COMMENT '已发 SupplierClaimSettled 的时间（只发一次）',
  ADD COLUMN settlement_type  VARCHAR(24)  NULL COMMENT 'REFUND_TO_BALANCE / RECEIVABLE / RESHIP / REJECTED',
  ADD COLUMN evidence         JSON         NULL COMMENT '提交时的证据链接（https，不含个人信息）',
  ADD COLUMN note             VARCHAR(500) NULL COMMENT '说明（提交说明、线下结果说明）',
  ADD COLUMN offline          TINYINT      NOT NULL DEFAULT 0 COMMENT '1 = 线下索赔（供应商没有索赔端口，运营登记结果）',
  ADD KEY idx_supply_claim_status (status, last_synced_at);

ALTER TABLE supply_wallet_txn
  ADD COLUMN ref_claim VARCHAR(64) NULL COMMENT '关联的供应商索赔单 id 或平台索赔单号' AFTER ref_order,
  ADD KEY idx_supply_wallet_txn_time (connection_id, event_time);

CREATE TABLE supply_recon_diff (
  id              BIGINT        NOT NULL PRIMARY KEY,
  supplier_id     BIGINT        NOT NULL,
  connection_id   VARCHAR(64)   NOT NULL,
  business_day    DATE          NOT NULL COMMENT '对账业务日（America/Los_Angeles）',
  diff_type       VARCHAR(24)   NOT NULL COMMENT 'PO_UNPAID / AMOUNT_MISMATCH / CLAIM_UNREFUNDED / WALLET_ONLY',
  ref_type        VARCHAR(16)   NOT NULL COMMENT 'PO / CLAIM / TXN',
  ref_id          VARCHAR(64)   NOT NULL COMMENT '采购单号 / 索赔单号 / 供应商流水号',
  expected_amount DECIMAL(18,2) NULL     COMMENT '本地应有金额（采购实付、索赔退款）',
  actual_amount   DECIMAL(18,2) NULL     COMMENT '流水金额',
  currency        CHAR(3)       NOT NULL DEFAULT 'USD',
  status          VARCHAR(20)   NOT NULL COMMENT 'PENDING_NEXT_DAY / OPEN / RESOLVED / IGNORED / AUTO_CLOSED',
  detected_on     DATE          NOT NULL COMMENT '首次发现的对账运行日',
  note            VARCHAR(500)  NULL,
  resolved_by     BIGINT        NULL,
  resolved_at     DATETIME(3)   NULL,
  version         INT           NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_recon_diff (connection_id, diff_type, ref_type, ref_id),
  KEY idx_supply_recon_diff_status (status, business_day)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商余额流水对账差异（S9；跨日时点差先 PENDING_NEXT_DAY，次日仍不平转 OPEN）';

CREATE TABLE supply_wallet_snapshot (
  id            BIGINT        NOT NULL PRIMARY KEY,
  supplier_id   BIGINT        NOT NULL,
  connection_id VARCHAR(64)   NOT NULL,
  available     DECIMAL(18,2) NOT NULL,
  frozen        DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency      CHAR(3)       NOT NULL,
  source        VARCHAR(16)   NOT NULL COMMENT 'WEBHOOK（WalletChanged）/ QUERY（balance 查询）',
  observed_at   DATETIME(3)   NOT NULL,
  created_at    DATETIME(3)   NOT NULL,
  KEY idx_supply_wallet_snapshot (connection_id, observed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商余额快照（S9；水位告警取最新一条）';
