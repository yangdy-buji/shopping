-- 归属：fulfillment（迭代 5 切片 5A：服务券与数字凭证，专题“虚拟商品与租赁”；变更 iteration-5 #1–#29）。
-- 只做前向兼容变更：新表 + 既有表追加可空 / 有默认值的列。

-- 履约单：虚拟履约失败重试（凭证池不足等）与人工队列
ALTER TABLE fulfillment_order
  ADD COLUMN retry_count   INT          NOT NULL DEFAULT 0 COMMENT '虚拟履约失败次数',
  ADD COLUMN next_retry_at DATETIME(3)  NULL     COMMENT '下次自动重试；超过上限为空（转人工）',
  ADD COLUMN last_error    VARCHAR(64)  NULL     COMMENT '最近一次失败的错误码',
  ADD KEY idx_retry (status, next_retry_at);

-- 履约单行：虚拟履约重试需要的下单快照
ALTER TABLE fulfillment_item
  ADD COLUMN title              VARCHAR(255)  NULL,
  ADD COLUMN pay_amount         DECIMAL(18,2) NULL COMMENT '行实付（含税）',
  ADD COLUMN fulfillment_config JSON          NULL COMMENT '下单时 offer.fulfillment_config 快照（虚拟商品）';

CREATE TABLE voucher (
  id                      BIGINT        NOT NULL PRIMARY KEY,
  voucher_no              VARCHAR(32)   NOT NULL,
  fulfillment_no          VARCHAR(32)   NOT NULL,
  order_no                VARCHAR(32)   NOT NULL,
  item_id                 BIGINT        NOT NULL,
  unit_seq                INT           NOT NULL COMMENT '同一行第几张券（买 2 份就是 2 张券）',
  buyer_id                BIGINT        NOT NULL,
  seller_id               BIGINT        NOT NULL,
  offer_id                BIGINT        NOT NULL,
  product_id              BIGINT        NOT NULL,
  title                   VARCHAR(255)  NOT NULL,
  total_uses              INT           NOT NULL,
  used_uses               INT           NOT NULL DEFAULT 0,
  frozen_uses             INT           NOT NULL DEFAULT 0,
  refunded_uses           INT           NOT NULL DEFAULT 0,
  expired_uses            INT           NOT NULL DEFAULT 0 COMMENT '到期作废的次数（不自动退款的策略）',
  pay_amount              DECIMAL(18,2) NOT NULL COMMENT '本券分摊的行实付（含税；末张吸收尾差）',
  refunded_amount         DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency                CHAR(3)       NOT NULL DEFAULT 'USD',
  status                  VARCHAR(32)   NOT NULL COMMENT 'UNUSED / PARTIALLY_USED / USED_UP / REFUNDED / EXPIRED；退款中由 frozen_uses > 0 派生',
  refund_policy           VARCHAR(24)   NOT NULL COMMENT 'ANYTIME / EXPIRE_AUTO_REFUND / NON_REFUNDABLE',
  max_uses_per_redemption INT           NOT NULL DEFAULT 1,
  valid_from              DATETIME(3)   NOT NULL,
  valid_to                DATETIME(3)   NOT NULL,
  store_scope             JSON          NOT NULL COMMENT '{"all":false,"storeIds":[..]}',
  backup_code_hash        CHAR(64)      NOT NULL COMMENT 'HMAC(8 位备用码)，查券用',
  backup_code_cipher      VARBINARY(256) NOT NULL COMMENT '备用码密文（只展示给持有人）',
  phone_last4_hash        CHAR(64)      NULL     COMMENT 'HMAC(买家手机号后 4 位)；下单无手机号为空',
  expiry_reminded_at      DATETIME(3)   NULL     COMMENT '到期前提醒已发',
  expired_at              DATETIME(3)   NULL,
  version                 INT           NOT NULL DEFAULT 0,
  created_at              DATETIME(3)   NOT NULL,
  updated_at              DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (voucher_no),
  UNIQUE KEY uk_order_item_seq (order_no, item_id, unit_seq),
  KEY idx_buyer (buyer_id, created_at),
  KEY idx_expire (status, valid_to),
  KEY idx_backup (backup_code_hash),
  KEY idx_updated (updated_at),
  CONSTRAINT chk_voucher_uses CHECK (used_uses + frozen_uses + refunded_uses + expired_uses <= total_uses)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务券（一份服务一张券）';

CREATE TABLE voucher_redemption (
  id             BIGINT       NOT NULL PRIMARY KEY,
  redemption_no  VARCHAR(32)  NOT NULL,
  voucher_no     VARCHAR(32)  NOT NULL,
  order_no       VARCHAR(32)  NOT NULL,
  seller_id      BIGINT       NOT NULL,
  uses           INT          NOT NULL,
  store_id       BIGINT       NOT NULL,
  operator_id    BIGINT       NOT NULL,
  device_id      VARCHAR(64)  NULL,
  request_id     VARCHAR(64)  NOT NULL COMMENT '核销幂等键',
  redeemed_at    DATETIME(3)  NOT NULL,
  reversed_at    DATETIME(3)  NULL,
  reversed_by    BIGINT       NULL,
  UNIQUE KEY uk_no (redemption_no),
  UNIQUE KEY uk_request (seller_id, request_id),
  KEY idx_voucher (voucher_no, redeemed_at),
  KEY idx_store_time (seller_id, store_id, redeemed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务券核销流水';

CREATE TABLE credential_pool (
  id                  BIGINT          NOT NULL PRIMARY KEY,
  seller_id           BIGINT          NOT NULL,
  offer_id            BIGINT          NOT NULL,
  batch_no            VARCHAR(64)     NOT NULL,
  secret_cipher       VARBINARY(2048) NOT NULL COMMENT 'AES-GCM 密文',
  secret_fingerprint  CHAR(64)        NOT NULL COMMENT 'HMAC(offer + 凭证)，导入去重',
  status              VARCHAR(16)     NOT NULL COMMENT 'AVAILABLE / ALLOCATED / VOIDED',
  allocated_order_no  VARCHAR(32)     NULL,
  allocated_item_id   BIGINT          NULL,
  allocated_at        DATETIME(3)     NULL,
  voided_at           DATETIME(3)     NULL,
  created_at          DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_fingerprint (offer_id, secret_fingerprint),
  KEY idx_offer_status (offer_id, status, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '数字凭证库存池（分配用 FOR UPDATE SKIP LOCKED）';

CREATE TABLE credential_import_batch (
  id           BIGINT       NOT NULL PRIMARY KEY,
  seller_id    BIGINT       NOT NULL,
  offer_id     BIGINT       NOT NULL,
  batch_no     VARCHAR(64)  NOT NULL,
  imported     INT          NOT NULL,
  duplicates   INT          NOT NULL,
  rejected     INT          NOT NULL,
  operator_id  BIGINT       NOT NULL,
  created_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_batch (seller_id, batch_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '凭证导入批次（幂等键 seller + batchNo）';

CREATE TABLE credential_delivery (
  id               BIGINT        NOT NULL PRIMARY KEY,
  delivery_no      VARCHAR(32)   NOT NULL,
  fulfillment_no   VARCHAR(32)   NOT NULL,
  order_no         VARCHAR(32)   NOT NULL,
  item_id          BIGINT        NOT NULL,
  unit_seq         INT           NOT NULL COMMENT '同一行第几份凭证',
  buyer_id         BIGINT        NOT NULL,
  seller_id        BIGINT        NOT NULL,
  offer_id         BIGINT        NOT NULL,
  title            VARCHAR(255)  NOT NULL,
  source           VARCHAR(16)   NOT NULL COMMENT 'POOL（PROVISIONED 二期）',
  credential_ref   VARCHAR(64)   NOT NULL COMMENT 'credential_pool.id',
  channel          VARCHAR(16)   NOT NULL COMMENT 'LINK（邮件只发查看链接）/ EMAIL（随邮件明文发送）',
  pay_amount       DECIMAL(18,2) NOT NULL COMMENT '本份分摊的行实付（含税；末份吸收尾差）',
  refunded_amount  DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  status           VARCHAR(16)   NOT NULL COMMENT 'SENT / VIEWED / REFUNDING / VOIDED',
  refund_from      VARCHAR(16)   NULL     COMMENT '进入 REFUNDING 前的状态（解冻时恢复）',
  sent_at          DATETIME(3)   NULL,
  first_viewed_at  DATETIME(3)   NULL     COMMENT '售后判断：未查看可退',
  view_count       INT           NOT NULL DEFAULT 0,
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (delivery_no),
  UNIQUE KEY uk_order_item_seq (order_no, item_id, unit_seq),
  KEY idx_buyer (buyer_id, created_at),
  KEY idx_updated (updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '数字凭证发放记录（每份一条）';

CREATE TABLE virtual_refund_freeze (
  id           BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no VARCHAR(32)   NOT NULL,
  order_no     VARCHAR(32)   NOT NULL,
  item_id      BIGINT        NOT NULL,
  ref_type     VARCHAR(16)   NOT NULL COMMENT 'VOUCHER / CREDENTIAL',
  ref_no       VARCHAR(32)   NOT NULL COMMENT 'voucher_no / delivery_no',
  uses         INT           NOT NULL DEFAULT 0 COMMENT '服务券冻结次数（凭证为 0）',
  amount       DECIMAL(18,2) NOT NULL,
  currency     CHAR(3)       NOT NULL DEFAULT 'USD',
  status       VARCHAR(16)   NOT NULL COMMENT 'FROZEN / REVOKED / UNFROZEN',
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_aftersale_ref (aftersale_no, ref_no),
  KEY idx_order (order_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '虚拟商品退款冻结（幂等键 aftersaleNo；revoke / unfreeze 按它处理）';

CREATE TABLE credential_pool_alert (
  offer_id    BIGINT       NOT NULL PRIMARY KEY,
  alerted_on  DATE         NOT NULL COMMENT '最近一次低库存提醒的业务日（每天最多一次）',
  updated_at  DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '凭证池低库存提醒去重';
