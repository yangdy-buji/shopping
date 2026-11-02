-- 归属：promotion。迭代 3 切片 2 营销真实规则（设计“营销与优惠·表结构”）：满减 / 包邮活动、券模板（含运费券）、买家券、领券身份计数、
-- 新客名额、优惠码、优惠占用流水。promotion_order_lock（迭代 2 #56）保留为父单级头：lock 幂等、释放墓碑与 getUsage；
-- promotion_usage 按“父单 + 活动 / 券”一行记录本单占用（预算、券状态、退款冲回的依据）。
-- 偏差（iteration-3 #60–#66）：coupon 增加 face_value（赔付券面额 = 赔付金额）、request_id（领券 / 兑换幂等）、expiring_notified_at（到期提醒去重）；
-- issue_batch_no 加长为 64（赔付券用 COMP:{compensationNo}）；promo_code 增加 budget / used_amount（通用码预算）；
-- 新增 coupon_issue_batch（发券批次）、promotion_order_item 与 promotion_refund（退款判定“整父单 GOODS 行已退完”与 onRefund 幂等）。
-- 买赠（GIFT）不在本迭代：promotion 的赠品列按设计保留，gift_claim_identity 随买赠迭代建。

CREATE TABLE promotion (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  seller_id          BIGINT        NOT NULL COMMENT '一期为 1',
  type               VARCHAR(32)   NOT NULL COMMENT 'ORDER_THRESHOLD 满减 / FREE_SHIPPING 包邮 / GIFT 买赠',
  name               VARCHAR(128)  NOT NULL,
  scope              JSON          NOT NULL COMMENT 'ScopeRule',
  rules              JSON          NOT NULL COMMENT 'ThresholdRules / FreeShippingRule / GiftRule',
  include_sale_price TINYINT       NOT NULL DEFAULT 1 COMMENT '限时价商品是否参与',
  exclusive          TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 互斥（一期仅 GIFT 可设）',
  start_at           DATETIME(3)   NOT NULL,
  end_at             DATETIME(3)   NULL COMMENT 'NULL 表示长期',
  budget             DECIMAL(18,2) NULL COMMENT '优惠总额上限，NULL 不限',
  used_amount        DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '锁定 + 已用；关单回减，退款不回减',
  gift_quota         INT           NULL,
  gift_used          INT           NOT NULL DEFAULT 0,
  currency           CHAR(3)       NOT NULL DEFAULT 'USD',
  bearer             VARCHAR(16)   NOT NULL DEFAULT 'PLATFORM' COMMENT 'PLATFORM（须设 budget）/ SELLER',
  priority           INT           NOT NULL DEFAULT 0 COMMENT '同类活动优惠相同取 priority 高者',
  terms_version      VARCHAR(32)   NULL,
  status             VARCHAR(32)   NOT NULL COMMENT 'DRAFT / SCHEDULED / ACTIVE / PAUSED / ENDED（起止时间读时判定）',
  budget_alerted     TINYINT       NOT NULL DEFAULT 0 COMMENT '已发预算告警的最高百分比档：0 / 80 / 100',
  created_by         BIGINT        NOT NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  KEY idx_seller_status (seller_id, status, start_at),
  KEY idx_type_active (type, status, start_at, end_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '营销活动';

CREATE TABLE coupon_template (
  id                   BIGINT        NOT NULL PRIMARY KEY,
  seller_id            BIGINT        NOT NULL,
  name                 VARCHAR(128)  NOT NULL,
  type                 VARCHAR(32)   NOT NULL COMMENT 'AMOUNT_OFF / PERCENT_OFF / SHIPPING_OFF',
  face_value           DECIMAL(18,2) NULL COMMENT 'AMOUNT_OFF 面额；SHIPPING_OFF 抵扣上限，NULL 表示运费全免',
  percent_off          DECIMAL(5,2)  NULL COMMENT 'PERCENT_OFF：10.00 表示减 10%',
  max_discount         DECIMAL(18,2) NULL COMMENT '百分比券封顶',
  threshold            DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency             CHAR(3)       NOT NULL DEFAULT 'USD',
  scope                JSON          NOT NULL COMMENT 'ScopeRule',
  validity_type        VARCHAR(16)   NOT NULL COMMENT 'FIXED / RELATIVE',
  valid_from           DATETIME(3)   NULL,
  valid_to             DATETIME(3)   NULL,
  valid_days           INT           NULL,
  total_quantity       INT           NULL COMMENT 'NULL 不限',
  issued_count         INT           NOT NULL DEFAULT 0,
  per_user_limit       INT           NOT NULL DEFAULT 1,
  distribution         VARCHAR(16)   NOT NULL COMMENT 'CLAIM / ISSUE / CODE',
  purpose              VARCHAR(16)   NOT NULL DEFAULT 'MARKETING' COMMENT 'MARKETING / COMPENSATION',
  audience             JSON          NULL COMMENT 'AudienceRule',
  stack_with_threshold TINYINT       NOT NULL DEFAULT 1,
  return_on_refund     TINYINT       NOT NULL DEFAULT 1,
  budget               DECIMAL(18,2) NULL,
  used_amount          DECIMAL(18,2) NOT NULL DEFAULT 0,
  bearer               VARCHAR(16)   NOT NULL DEFAULT 'PLATFORM',
  terms_version        VARCHAR(32)   NOT NULL,
  status               VARCHAR(32)   NOT NULL COMMENT 'DRAFT / ACTIVE / PAUSED / ENDED',
  budget_alerted       TINYINT       NOT NULL DEFAULT 0 COMMENT '已发预算告警的最高百分比档：0 / 80 / 100',
  created_by           BIGINT        NOT NULL,
  version              INT           NOT NULL DEFAULT 0,
  created_at           DATETIME(3)   NOT NULL,
  updated_at           DATETIME(3)   NOT NULL,
  KEY idx_seller_status (seller_id, status),
  KEY idx_distribution (distribution, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '券模板';

CREATE TABLE coupon (
  id                   BIGINT        NOT NULL PRIMARY KEY,
  template_id          BIGINT        NOT NULL,
  seller_id            BIGINT        NOT NULL,
  buyer_id             BIGINT        NOT NULL,
  source               VARCHAR(16)   NOT NULL COMMENT 'CLAIM / ISSUE / CODE / COMPENSATION',
  code_id              BIGINT        NULL,
  issue_batch_no       VARCHAR(64)   NULL COMMENT '批量发放批次号或 COMP:{赔付单号}，用于幂等',
  request_id           VARCHAR(64)   NULL COMMENT '领券 / 兑换的幂等键',
  face_value           DECIMAL(18,2) NULL COMMENT '覆盖模板面额（赔付券 = 赔付金额），NULL 用模板',
  status               VARCHAR(16)   NOT NULL COMMENT 'AVAILABLE / LOCKED / USED / EXPIRED / VOIDED',
  valid_from           DATETIME(3)   NOT NULL,
  valid_to             DATETIME(3)   NOT NULL,
  locked_order_no      VARCHAR(32)   NULL,
  locked_at            DATETIME(3)   NULL,
  used_order_no        VARCHAR(32)   NULL,
  used_at              DATETIME(3)   NULL,
  discount_amount      DECIMAL(18,2) NULL,
  currency             CHAR(3)       NOT NULL DEFAULT 'USD',
  void_reason          VARCHAR(255)  NULL,
  expiring_notified_at DATETIME(3)   NULL COMMENT '已发到期提醒（CouponExpiring）',
  version              INT           NOT NULL DEFAULT 0,
  created_at           DATETIME(3)   NOT NULL,
  updated_at           DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_batch_buyer (issue_batch_no, buyer_id),
  UNIQUE KEY uk_buyer_request (buyer_id, request_id),
  KEY idx_buyer_status (buyer_id, status, valid_to),
  KEY idx_template_status (template_id, status),
  KEY idx_locked_order (locked_order_no),
  KEY idx_expire (status, valid_to)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '买家券';

CREATE TABLE coupon_claim_identity (
  template_id    BIGINT       NOT NULL,
  identity_type  VARCHAR(16)  NOT NULL COMMENT 'ACCOUNT / ADDRESS / PAYMENT / DEVICE',
  identity_hash  CHAR(64)     NOT NULL COMMENT 'HMAC，原值不落库',
  claim_count    INT          NOT NULL DEFAULT 0,
  last_coupon_id BIGINT       NOT NULL,
  updated_at     DATETIME(3)  NOT NULL,
  PRIMARY KEY (template_id, identity_type, identity_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '领券身份计数';

CREATE TABLE new_buyer_quota (
  identity_type    VARCHAR(16)  NOT NULL COMMENT 'ACCOUNT / ADDRESS / DEVICE（lock 时写）/ PAYMENT（checkIdentityOnPay 时写）',
  identity_hash    CHAR(64)     NOT NULL,
  parent_order_no  VARCHAR(32)  NOT NULL,
  status           VARCHAR(16)  NOT NULL COMMENT 'LOCKED / USED；关单删除 LOCKED 行，USED 永久保留',
  created_at       DATETIME(3)  NOT NULL,
  updated_at       DATETIME(3)  NOT NULL,
  PRIMARY KEY (identity_type, identity_hash),
  KEY idx_parent (parent_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '新客名额（新客优惠并发防护）';

CREATE TABLE promo_code (
  id              BIGINT        NOT NULL PRIMARY KEY,
  template_id     BIGINT        NOT NULL,
  seller_id       BIGINT        NOT NULL,
  code            VARCHAR(32)   NOT NULL COMMENT '统一转大写；一次性码至少 10 位，去掉 0/O/1/I 等易混字符',
  kind            VARCHAR(16)   NOT NULL COMMENT 'PUBLIC 通用码 / ONE_TIME 一次性码',
  batch_no        VARCHAR(32)   NULL,
  max_redemptions INT           NULL COMMENT '通用码总兑换上限；一次性码为 1',
  redeemed_count  INT           NOT NULL DEFAULT 0,
  budget          DECIMAL(18,2) NULL COMMENT '通用码预算（锁定 + 已用优惠额）',
  used_amount     DECIMAL(18,2) NOT NULL DEFAULT 0,
  alerted         TINYINT       NOT NULL DEFAULT 0 COMMENT '已发 80% / 100% 告警档',
  status          VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / DISABLED / EXHAUSTED',
  created_by      BIGINT        NOT NULL,
  version         INT           NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_code (code),
  KEY idx_template (template_id),
  KEY idx_batch (batch_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '优惠码';

CREATE TABLE promotion_usage (
  id               BIGINT        NOT NULL PRIMARY KEY,
  parent_order_no  VARCHAR(32)   NOT NULL,
  buyer_id         BIGINT        NOT NULL,
  seller_id        BIGINT        NOT NULL,
  promo_kind       VARCHAR(32)   NOT NULL COMMENT 'ORDER_PROMO / COUPON / SHIPPING_PROMO / GIFT_PROMO',
  ref_type         VARCHAR(16)   NOT NULL COMMENT 'PROMOTION / COUPON',
  ref_id           BIGINT        NOT NULL,
  template_id      BIGINT        NULL,
  code_id          BIGINT        NULL COMMENT '经优惠码兑换的券',
  amount           DECIMAL(18,2) NOT NULL,
  gift_sets        INT           NULL,
  gift_lines       JSON          NULL,
  refunded_amount  DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  bearer           VARCHAR(16)   NOT NULL,
  purpose          VARCHAR(16)   NULL COMMENT '仅 COUPON：MARKETING / COMPENSATION（赔付券不进营销统计）',
  allocations      JSON          NOT NULL COMMENT '[{key, amount}]：行键或分组键',
  status           VARCHAR(16)   NOT NULL COMMENT 'LOCKED / USED / RELEASED / RETURNED',
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_order_ref (parent_order_no, ref_type, ref_id),
  KEY idx_ref_status (ref_type, ref_id, status),
  KEY idx_buyer (buyer_id, created_at),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '优惠占用';

CREATE TABLE coupon_issue_batch (
  batch_no      VARCHAR(64)  NOT NULL PRIMARY KEY,
  seller_id     BIGINT       NOT NULL,
  template_id   BIGINT       NOT NULL,
  target_type   VARCHAR(16)  NOT NULL COMMENT 'BUYER_LIST / SINGLE / SEGMENT / FILE',
  buyer_ids     JSON         NULL COMMENT '名单（BUYER_LIST / SINGLE）',
  case_no       VARCHAR(32)  NULL,
  notify        TINYINT      NOT NULL DEFAULT 0,
  planned       INT          NOT NULL DEFAULT 0,
  issued        INT          NOT NULL DEFAULT 0,
  skipped       INT          NOT NULL DEFAULT 0,
  status        VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / DONE / FAILED',
  fail_reason   VARCHAR(255) NULL,
  operator_id   BIGINT       NOT NULL,
  version       INT          NOT NULL DEFAULT 0,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发券批次（异步执行）';

CREATE TABLE promotion_order_item (
  item_id          BIGINT        NOT NULL PRIMARY KEY,
  parent_order_no  VARCHAR(32)   NOT NULL,
  order_no         VARCHAR(32)   NOT NULL,
  item_type        VARCHAR(16)   NOT NULL COMMENT 'GOODS / GIFT / SERVICE',
  quantity         DECIMAL(18,4) NOT NULL,
  refunded_qty     DECIMAL(18,4) NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  KEY idx_parent (parent_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '有优惠占用的父单订单行（OrderPaid 写入）：判定整父单 GOODS 行是否退完';

CREATE TABLE promotion_refund (
  aftersale_no     VARCHAR(32)   NOT NULL PRIMARY KEY,
  parent_order_no  VARCHAR(32)   NOT NULL,
  whole_refunded   TINYINT       NOT NULL,
  created_at       DATETIME(3)   NOT NULL,
  KEY idx_parent (parent_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'onRefund 幂等（按售后单号）';

-- 默认赔付券模板（issueCompensationCoupon 未指定模板时使用）：无门槛、全场、365 天、不占营销预算
INSERT INTO coupon_template (id, seller_id, name, type, face_value, threshold, currency, scope, validity_type, valid_days,
  per_user_limit, distribution, purpose, stack_with_threshold, return_on_refund, bearer, terms_version, status, created_by,
  version, created_at, updated_at)
VALUES (1, 1, 'Service credit', 'AMOUNT_OFF', NULL, 0, 'USD',
  JSON_OBJECT('includeServices', false, 'subscriptionFirstPeriodOnly', true), 'RELATIVE', 365,
  1000000, 'ISSUE', 'COMPENSATION', 1, 1, 'PLATFORM', 'compensation-v1', 'ACTIVE', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
