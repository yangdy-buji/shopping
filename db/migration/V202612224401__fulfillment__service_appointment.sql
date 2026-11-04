-- 迭代 6 切片 6A 上门服务（履约与物流“上门服务履约”表结构）。一期第三方走运营代录，不建 provider_api_inbox（开放 API 未做，变更 iteration-5 #146）。
-- 相对设计：service_work_order 增加 quantity、required_licenses、service_state、window_start/end（UTC）、time_zone、goods_delivered_at、expire_at、visit_reminded_at。
CREATE TABLE service_provider (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider_code      VARCHAR(32)   NOT NULL,
  provider_type      VARCHAR(16)   NOT NULL COMMENT 'SELF / THIRD_PARTY',
  seller_id          BIGINT        NOT NULL COMMENT '签约方商家；一期自营 = 1',
  name               VARCHAR(128)  NOT NULL,
  contact_cipher     VARBINARY(1024) NOT NULL COMMENT '联系电话与邮箱 JSON，应用层加密',
  integration_mode   VARCHAR(16)   NOT NULL COMMENT 'APP 自营技师端 / MANUAL 运营代录；OPEN_API 二期',
  callback_url       VARCHAR(512)  NULL,
  rating             DECIMAL(4,2)  NOT NULL DEFAULT 5.00,
  priority           INT           NOT NULL DEFAULT 100 COMMENT '越小越优先',
  status             VARCHAR(16)   NOT NULL COMMENT 'PENDING_REVIEW / ACTIVE / SUSPENDED / TERMINATED',
  suspend_reason     VARCHAR(64)   NULL COMMENT 'LICENSE_EXPIRED / QUALITY / MANUAL',
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_code (provider_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务方';

CREATE TABLE provider_license (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider_id        BIGINT        NOT NULL,
  technician_id      BIGINT        NULL COMMENT '为空表示服务方级资质',
  license_type       VARCHAR(32)   NOT NULL COMMENT 'STATE_CONTRACTOR / GENERAL_LIABILITY / WORKERS_COMP / EPA_608 / STATE_TRADE / BACKGROUND_CHECK',
  license_no         VARCHAR(64)   NOT NULL,
  issuing_state      CHAR(2)       NULL,
  scope              VARCHAR(64)   NULL,
  file_key           VARCHAR(256)  NULL,
  valid_from         DATE          NOT NULL,
  valid_to           DATE          NOT NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'PENDING_REVIEW / VALID / EXPIRING / EXPIRED / REJECTED',
  reviewed_by        BIGINT        NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  KEY idx_provider (provider_id, technician_id),
  KEY idx_expire (status, valid_to)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务方与技师资质';

CREATE TABLE service_technician (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider_id        BIGINT        NOT NULL,
  name               VARCHAR(64)   NOT NULL,
  phone_cipher       VARBINARY(256) NOT NULL COMMENT '应用层加密；对买家只展示掩码',
  phone_masked       VARCHAR(32)   NOT NULL,
  user_id            BIGINT        NULL COMMENT '自营技师登录账号（管理后台账号 id）',
  skills             VARCHAR(256)  NOT NULL COMMENT '逗号分隔的服务类型',
  home_zip           VARCHAR(10)   NOT NULL,
  daily_capacity     INT           NOT NULL DEFAULT 4,
  status             VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / ON_LEAVE / SUSPENDED / LEFT',
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  KEY idx_provider (provider_id, status),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '技师';

CREATE TABLE service_area (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider_id        BIGINT        NOT NULL,
  zip_prefix         VARCHAR(10)   NOT NULL COMMENT '3 位前缀或 5 位邮编，精确匹配优先',
  service_type       VARCHAR(24)   NOT NULL,
  time_zone          VARCHAR(40)   NOT NULL,
  lead_days          INT           NOT NULL DEFAULT 2,
  status             VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / PAUSED',
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_area (provider_id, zip_prefix, service_type),
  KEY idx_lookup (zip_prefix, service_type, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务区域';

CREATE TABLE service_capacity_slot (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  provider_id        BIGINT        NOT NULL,
  service_date       DATE          NOT NULL,
  window_code        VARCHAR(16)   NOT NULL COMMENT 'AM / MID / PM，由服务方配置',
  window_start       TIME          NOT NULL,
  window_end         TIME          NOT NULL,
  capacity           INT           NOT NULL,
  held               INT           NOT NULL DEFAULT 0,
  booked             INT           NOT NULL DEFAULT 0,
  status             VARCHAR(16)   NOT NULL COMMENT 'OPEN / CLOSED',
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_slot (provider_id, service_date, window_code),
  KEY idx_date (service_date, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务方 × 日期 × 时间窗产能';

CREATE TABLE slot_hold (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  hold_no            VARCHAR(32)   NOT NULL,
  slot_id            BIGINT        NOT NULL,
  buyer_id           BIGINT        NOT NULL,
  checkout_token     VARCHAR(64)   NOT NULL COMMENT '结算会话 sid',
  item_key           VARCHAR(128)  NOT NULL COMMENT '服务行键',
  parent_order_no    VARCHAR(32)   NULL,
  order_no           VARCHAR(32)   NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'HELD / BOOKED / RELEASED / EXPIRED',
  expires_at         DATETIME(3)   NOT NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_hold_no (hold_no),
  KEY idx_checkout (checkout_token, item_key),
  KEY idx_parent (parent_order_no),
  KEY idx_expire (status, expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '时段占用';

CREATE TABLE service_work_order (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  work_order_no      VARCHAR(32)   NOT NULL,
  fulfillment_no     VARCHAR(32)   NOT NULL,
  order_no           VARCHAR(32)   NOT NULL,
  item_id            BIGINT        NOT NULL COMMENT '服务子行',
  parent_item_id     BIGINT        NOT NULL COMMENT '被服务的主商品行',
  seller_id          BIGINT        NOT NULL,
  buyer_id           BIGINT        NOT NULL,
  service_offer_id   BIGINT        NOT NULL,
  service_product_id BIGINT        NOT NULL,
  service_type       VARCHAR(24)   NOT NULL,
  title              VARCHAR(255)  NULL,
  quantity           DECIMAL(18,3) NOT NULL,
  required_licenses  VARCHAR(256)  NULL COMMENT '逗号分隔，取自服务产品所需资质快照',
  combined_with      VARCHAR(32)   NULL COMMENT '合并上门的工单号（HAUL_AWAY 随上门工单）',
  delivery_no        VARCHAR(32)   NULL COMMENT '送装一体关联的发货单',
  address_snapshot   VARBINARY(2048) NOT NULL COMMENT '服务地址 JSON，应用层 AES-GCM 加密',
  service_zip        VARCHAR(10)   NOT NULL,
  service_state      CHAR(2)       NULL,
  provider_id        BIGINT        NULL,
  technician_id      BIGINT        NULL,
  slot_id            BIGINT        NULL,
  hold_no            VARCHAR(32)   NULL,
  scheduled_date     DATE          NULL,
  window_code        VARCHAR(16)   NULL,
  window_start       DATETIME(3)   NULL COMMENT '时段开始（UTC），24 小时改约判定用',
  window_end         DATETIME(3)   NULL,
  time_zone          VARCHAR(40)   NULL,
  status             VARCHAR(24)   NOT NULL COMMENT 'PENDING_SCHEDULE / SCHEDULED / DISPATCHED / IN_PROGRESS / COMPLETED / FAILED / CANCELLED',
  reschedule_count   INT           NOT NULL DEFAULT 0,
  no_show_count      INT           NOT NULL DEFAULT 0,
  reassign_count     INT           NOT NULL DEFAULT 0,
  fail_reason        VARCHAR(32)   NULL COMMENT 'BUYER_NO_SHOW / SITE_NOT_READY / PRODUCT_DAMAGED / NO_CAPACITY / OTHER',
  cancel_reason      VARCHAR(32)   NULL COMMENT 'MAIN_ITEM_REFUNDED / AFTERSALE_REFUND / BUYER_CANCEL / ORDER_CLOSED / SCHEDULE_EXPIRED / COMBINED_CANCELLED',
  hold_biz_no        VARCHAR(32)   NULL COMMENT '非空 = 被该售后单暂停：不派单、技师端不展示，状态不变',
  redo_of            VARCHAR(32)   NULL,
  seq                INT           NOT NULL DEFAULT 0,
  goods_delivered_at DATETIME(3)   NULL COMMENT '主商品签收时间，签收后才可预约（送装一体为空）',
  schedule_due_at    DATETIME(3)   NULL COMMENT '下一次待预约提醒点',
  expire_at          DATETIME(3)   NULL COMMENT '签收 + 60 天，仍未预约则取消',
  visit_reminded_at  DATETIME(3)   NULL COMMENT '上门前一天提醒已发',
  started_at         DATETIME(3)   NULL,
  completed_at       DATETIME(3)   NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_work_order_no (work_order_no),
  UNIQUE KEY uk_item (order_no, item_id, seq),
  KEY idx_provider_date (provider_id, scheduled_date, status),
  KEY idx_technician (technician_id, scheduled_date),
  KEY idx_status_due (status, schedule_due_at),
  KEY idx_status_expire (status, expire_at),
  KEY idx_status_window (status, window_start),
  KEY idx_delivery (delivery_no),
  KEY idx_combined (combined_with)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '服务工单';

CREATE TABLE work_order_log (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  work_order_no      VARCHAR(32)   NOT NULL,
  from_status        VARCHAR(24)   NULL,
  to_status          VARCHAR(24)   NOT NULL,
  action             VARCHAR(32)   NOT NULL COMMENT 'CREATE / SCHEDULE / RESCHEDULE / DISPATCH / REASSIGN / START / COMPLETE / NO_SHOW / FAIL / CANCEL / HOLD / RELEASE_HOLD / REDO / ADDRESS_CHANGED',
  operator_type      VARCHAR(16)   NOT NULL COMMENT 'BUYER / TECHNICIAN / OPS / SYSTEM',
  operator_id        VARCHAR(64)   NOT NULL,
  request_id         VARCHAR(64)   NULL COMMENT '幂等键（预约、完工、代录）',
  remark             VARCHAR(512)  NULL,
  created_at         DATETIME(3)   NOT NULL,
  KEY idx_wo (work_order_no, id),
  UNIQUE KEY uk_request (work_order_no, request_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '工单日志';

CREATE TABLE work_order_proof (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  work_order_no      VARCHAR(32)   NOT NULL,
  proof_type         VARCHAR(24)   NOT NULL COMMENT 'BEFORE_PHOTO / AFTER_PHOTO / SIGNATURE / OTP_CONFIRM / SITE_PHOTO / SERIAL_NO',
  file_key           VARCHAR(256)  NULL,
  content            VARCHAR(256)  NULL,
  geo_lat            DECIMAL(9,6)  NULL,
  geo_lng            DECIMAL(9,6)  NULL,
  operator_type      VARCHAR(16)   NOT NULL,
  operator_id        VARCHAR(64)   NOT NULL,
  created_at         DATETIME(3)   NOT NULL,
  KEY idx_wo (work_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '完工与异常凭证';

ALTER TABLE delivery_order
  ADD COLUMN service_provider_id BIGINT NULL COMMENT 'PROVIDER_DELIVERY 时实际提货的服务方' AFTER ship_mode,
  ADD COLUMN work_order_no VARCHAR(32) NULL COMMENT '关联的送装一体工单' AFTER service_provider_id;

ALTER TABLE fulfillment_item
  ADD COLUMN service_type VARCHAR(24) NULL COMMENT '仅 SERVICE 行' AFTER fulfillment_config;
