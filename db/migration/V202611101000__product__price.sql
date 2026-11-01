-- 归属：product（价格子域，价格模型“详细设计：表结构”）。价格表与阶梯价（price_list、volume_tier）为二期，不建。
-- 相对设计的细化（见 modules/product/CLAUDE.md“价格”）：
--   price_change_request 增加 current_amount（审批对照）、price_id（应用后写入的 offer_price.id，供 scheduleSale 幂等返回）、
--   review_reason（驳回原因）与 version（条件更新）；
--   price_change_log 增加唯一键 (offer_id, price_version)：价格版本按 offer 单调递增，并发改同一 offer 时后者冲突；
--   MSRP 行的 start_at / end_at 为核验有效期（核验通过时 = 核验时刻 / +90 天）。
CREATE TABLE offer_price (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  offer_id           BIGINT        NOT NULL,
  product_id         BIGINT        NOT NULL COMMENT '冗余；待审核新产品的 offer 不能设价，故始终非空',
  seller_id          BIGINT        NOT NULL,
  price_type         VARCHAR(32)   NOT NULL COMMENT 'REGULAR / SALE / MSRP / COST',
  amount             DECIMAL(18,2) NOT NULL,
  currency           CHAR(3)       NOT NULL DEFAULT 'USD',
  start_at           DATETIME(3)   NULL COMMENT 'SALE 必填；REGULAR 为生效时刻；MSRP 为核验时刻',
  end_at             DATETIME(3)   NULL COMMENT '空表示不限；MSRP 为核验有效期截止',
  price_list_id      BIGINT        NOT NULL DEFAULT 0 COMMENT '0 = 默认价；二期价格表',
  evidence_ref       VARCHAR(512)  NULL COMMENT 'MSRP 依据（对象存储地址或链接）',
  msrp_verify_status VARCHAR(32)   NULL COMMENT 'PENDING / VERIFIED / REJECTED，仅 MSRP',
  status             VARCHAR(32)   NOT NULL COMMENT 'SCHEDULED / ACTIVE / EXPIRED / CANCELED；取价不看 status，按窗口判断',
  version            INT           NOT NULL DEFAULT 0,
  created_by         BIGINT        NOT NULL,
  approved_by        BIGINT        NULL,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  KEY idx_offer_type (offer_id, price_list_id, price_type, status),
  KEY idx_product (product_id, price_type, status),
  KEY idx_schedule (status, start_at),
  KEY idx_expire (status, end_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'offer 价格（每种价格一行，带生效窗口）';

CREATE TABLE price_guardrail (
  id               BIGINT        NOT NULL PRIMARY KEY,
  scope            VARCHAR(16)   NOT NULL COMMENT 'OFFER / CATEGORY / GLOBAL，就近匹配',
  scope_id         BIGINT        NOT NULL DEFAULT 0,
  min_price        DECIMAL(18,2) NULL,
  max_price        DECIMAL(18,2) NULL,
  max_drop_pct     DECIMAL(5,2)  NULL COMMENT '单次最大降幅，建议 30.00',
  max_rise_pct     DECIMAL(5,2)  NULL,
  min_margin_pct   DECIMAL(5,2)  NULL,
  require_approval TINYINT       NOT NULL DEFAULT 0 COMMENT '触发时是否需主管审批（否则仅二次确认）',
  updated_by       BIGINT        NOT NULL,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_scope (scope, scope_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '价格护栏';

-- 全局默认护栏：单次降价超过 30% 须二次确认（价格模型“价格护栏与审批”建议值）
INSERT INTO price_guardrail (id, scope, scope_id, max_drop_pct, require_approval, updated_by, created_at, updated_at)
VALUES (1, 'GLOBAL', 0, 30.00, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

CREATE TABLE price_change_request (
  id             BIGINT        NOT NULL PRIMARY KEY,
  request_id     VARCHAR(64)   NOT NULL COMMENT '调用方幂等键',
  batch_id       BIGINT        NULL COMMENT '批量改价时同一批',
  seller_id      BIGINT        NOT NULL,
  offer_id       BIGINT        NOT NULL,
  product_id     BIGINT        NOT NULL,
  price_type     VARCHAR(32)   NOT NULL,
  current_amount DECIMAL(18,2) NULL COMMENT '提交时该类型的当前价，首次设价为空（审批时对照）',
  new_amount     DECIMAL(18,2) NOT NULL,
  currency       CHAR(3)       NOT NULL DEFAULT 'USD',
  start_at       DATETIME(3)   NULL,
  end_at         DATETIME(3)   NULL,
  source         VARCHAR(16)   NOT NULL COMMENT 'FORM / AGENT / BATCH / SCHEDULE',
  guardrail_hits JSON          NULL COMMENT '如 ["DROP_OVER_LIMIT","BELOW_COST"]',
  status         VARCHAR(32)   NOT NULL COMMENT 'APPLIED / NEED_CONFIRM / PENDING_APPROVAL / REJECTED / CANCELED',
  price_id       BIGINT        NULL COMMENT '应用后写入的 offer_price.id',
  operator_id    BIGINT        NOT NULL,
  approver_id    BIGINT        NULL,
  reason         VARCHAR(255)  NULL,
  review_reason  VARCHAR(255)  NULL COMMENT '审批驳回原因',
  version        INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_request (request_id, offer_id, price_type),
  KEY idx_seller_status (seller_id, status),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '改价单（所有改价入口的统一单据）';

CREATE TABLE price_change_log (
  id            BIGINT        NOT NULL PRIMARY KEY,
  offer_id      BIGINT        NOT NULL,
  product_id    BIGINT        NOT NULL,
  price_type    VARCHAR(32)   NOT NULL,
  old_amount    DECIMAL(18,2) NULL,
  new_amount    DECIMAL(18,2) NOT NULL,
  currency      CHAR(3)       NOT NULL,
  effective_at  DATETIME(3)   NOT NULL,
  source        VARCHAR(16)   NOT NULL,
  request_ref   BIGINT        NULL COMMENT 'price_change_request.id',
  operator_id   BIGINT        NOT NULL COMMENT '定时任务为 0',
  reason        VARCHAR(255)  NULL,
  price_version BIGINT        NOT NULL COMMENT '每个 offer 单调递增，写入订单行 price_version',
  created_at    DATETIME(3)   NOT NULL,
  KEY idx_offer_time (offer_id, effective_at),
  UNIQUE KEY uk_offer_version (offer_id, price_version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '价格变更日志（只追加）';

CREATE TABLE price_daily (
  offer_id        BIGINT        NOT NULL,
  biz_date        DATE          NOT NULL COMMENT '美国太平洋时间自然日',
  product_id      BIGINT        NOT NULL,
  effective_price DECIMAL(18,2) NOT NULL COMMENT '当日时间加权价',
  regular_price   DECIMAL(18,2) NOT NULL COMMENT '当日结束时的标准售价',
  currency        CHAR(3)       NOT NULL,
  on_sale         TINYINT       NOT NULL COMMENT '当日任一时段处于限时价',
  on_shelf        TINYINT       NOT NULL COMMENT '当日是否在售且有货；为 0 的日子不计入前期价生效天数',
  units_sold      DECIMAL(18,3) NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (offer_id, biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '每日价格快照（划线价合规证据）';

CREATE TABLE offer_reference_price (
  offer_id     BIGINT        NOT NULL PRIMARY KEY,
  product_id   BIGINT        NOT NULL,
  was_price    DECIMAL(18,2) NULL COMMENT '近 90 天生效 ≥ 28 天的最近一个非限时价',
  was_days     INT           NOT NULL DEFAULT 0 COMMENT '该价格 90 天内生效天数',
  sale_days_90 INT           NOT NULL DEFAULT 0,
  was_eligible TINYINT       NOT NULL DEFAULT 0 COMMENT 'was_days >= 28 且非“永久促销”',
  msrp         DECIMAL(18,2) NULL COMMENT '计算时有效的已核验 MSRP',
  currency     CHAR(3)       NOT NULL,
  computed_at  DATETIME(3)   NOT NULL,
  KEY idx_product (product_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '参考价（前期价与 MSRP 核验结果，每晚由 price_daily 计算）';
