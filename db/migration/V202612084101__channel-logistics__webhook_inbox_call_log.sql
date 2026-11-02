-- 归属：channel-logistics（契约 LogisticsWebhookApi / ChannelLogisticsApi，设计变更 iteration-3 #13；设计把 logistics_webhook_inbox 放在渠道网关库）。
-- 收件箱原文可能含收件城市与签收人，以 AES-GCM 密文保存，只用于排障。
-- logistics_outbound_call：每次写类外部调用一行（只存摘要，不存地址与姓名）；create_shipment 以 idempotency_key 唯一，
-- 先登记 Shipment 再购买，重试时若该 Shipment 已买到面单直接返回（EasyPost 无 Idempotency-Key，#44）。
-- carrier_mapping：标准承运商 ↔ 供应商承运商编码（设计在 fulfillment_db；只有渠道适配器使用，归渠道模块，#41）。

CREATE TABLE logistics_webhook_inbox (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider           VARCHAR(32)   NOT NULL,
  provider_event_id  VARCHAR(64)   NOT NULL,
  event_type         VARCHAR(64)   NOT NULL COMMENT 'tracker.updated / refund.successful / shipment.invoice.updated …',
  payload_enc        MEDIUMTEXT    NOT NULL COMMENT '原始请求体密文',
  status             VARCHAR(16)   NOT NULL COMMENT 'PUBLISHED / IGNORED',
  received_at        DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_provider_event (provider, provider_event_id),
  KEY idx_received (received_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '物流渠道 webhook 收件箱（验签后落库，按事件 ID 去重）';

CREATE TABLE logistics_outbound_call (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  provider              VARCHAR(32)   NOT NULL,
  operation             VARCHAR(32)   NOT NULL COMMENT 'CREATE_SHIPMENT / VOID / SUBSCRIBE / HANDOVER',
  idempotency_key       VARCHAR(64)   NULL,
  reference             VARCHAR(64)   NULL     COMMENT '发货单号或售后单号',
  provider_shipment_id  VARCHAR(64)   NULL,
  status                VARCHAR(16)   NOT NULL COMMENT 'CREATED / SUCCEEDED / FAILED',
  result                JSON          NULL     COMMENT '运单号、面单地址、费用（无个人信息）',
  error_code            VARCHAR(64)   NULL,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_idem (provider, operation, idempotency_key),
  KEY idx_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '物流渠道出站调用日志（create_shipment 防重复购买）';

CREATE TABLE carrier_mapping (
  provider               VARCHAR(32)  NOT NULL,
  carrier_code           VARCHAR(32)  NOT NULL,
  provider_carrier_code  VARCHAR(64)  NOT NULL,
  PRIMARY KEY (provider, carrier_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '标准承运商 ↔ 供应商承运商编码';

INSERT INTO carrier_mapping (provider, carrier_code, provider_carrier_code) VALUES
  ('easypost', 'USPS', 'USPS'),
  ('easypost', 'UPS', 'UPS'),
  ('easypost', 'FEDEX', 'FedEx'),
  ('easypost', 'DHL', 'DHLExpress'),
  ('easypost', 'ONTRAC', 'OnTrac');
