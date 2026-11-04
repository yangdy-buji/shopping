-- 归属：product（评价子域，设计“评价（一期迭代 1）”详细设计；迭代 5 切片 5B，变更 iteration-5 #30–#59）。
-- 表结构按设计；为区别于商品审核（product:review / product-reviews），代码与后台路由称 customer review。
-- 与设计相比的追加列与表（变更 #33–#37）：
--   review_eligibility.item_type / incentive_source；review.author_name（昵称脱敏快照）/ media_count / followup_count；
--   review_media.object_key / public_url；review_helpful_vote（点赞去重）；review_invite_optout（不再邀请评价）。

CREATE TABLE review_eligibility (
  item_id          BIGINT       NOT NULL PRIMARY KEY COMMENT '订单行 id',
  order_no         VARCHAR(32)  NOT NULL,
  user_id          BIGINT       NOT NULL,
  seller_id        BIGINT       NOT NULL,
  product_id       BIGINT       NOT NULL,
  family_id        BIGINT       NOT NULL COMMENT '评价按款汇总；同一买家同一款只保留一条有效主评',
  offer_id         BIGINT       NOT NULL,
  offer_snapshot   JSON         NOT NULL COMMENT '标题、规格、图片快照',
  source_event     VARCHAR(32)  NOT NULL COMMENT 'ORDER_COMPLETED（一期）；VOUCHER_FIRST_REDEEMED / CREDENTIAL_ISSUED 随 5A',
  incentive_source VARCHAR(32)  NULL COMMENT '激励来源（系统判定）：FREE_PRODUCT 等；为空表示无激励',
  eligible_from    DATETIME(3)  NOT NULL,
  expires_at       DATETIME(3)  NOT NULL COMMENT '可评价之日起 90 天（sys_config review.eligible-days）',
  status           VARCHAR(16)  NOT NULL COMMENT 'OPEN / REVIEWED / FOLLOWED_UP / EXPIRED',
  invited_at       DATETIME(3)  NULL COMMENT '邀评邮件事件发出时间（每单一封）',
  created_at       DATETIME(3)  NOT NULL,
  updated_at       DATETIME(3)  NOT NULL,
  KEY idx_user_status (user_id, status),
  KEY idx_user_family (user_id, family_id),
  KEY idx_invite (status, eligible_from, invited_at),
  KEY idx_order (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '可评价资格，由事件生成';

CREATE TABLE review (
  id              BIGINT        NOT NULL PRIMARY KEY,
  parent_id       BIGINT        NULL COMMENT '追评指向主评',
  seq             TINYINT       NOT NULL DEFAULT 0 COMMENT '0 主评 / 1 追评',
  item_id         BIGINT        NOT NULL COMMENT '最近一次提交所依据的订单行',
  user_id         BIGINT        NOT NULL,
  seller_id       BIGINT        NOT NULL,
  product_id      BIGINT        NOT NULL,
  offer_id        BIGINT        NOT NULL,
  offer_snapshot  JSON          NOT NULL,
  rating          TINYINT       NULL COMMENT '1-5；追评为空',
  content         VARCHAR(4000) NOT NULL,
  has_media       TINYINT       NOT NULL DEFAULT 0,
  family_id       BIGINT        NOT NULL,
  incentivized    TINYINT       NOT NULL DEFAULT 0 COMMENT '由系统按激励发放记录判定，须标注',
  author_relation VARCHAR(16)   NOT NULL DEFAULT 'BUYER' COMMENT 'BUYER / EMPLOYEE / AFFILIATE，员工与关联方须标明',
  author_name     VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '展示用昵称（已脱敏的快照）',
  status          VARCHAR(16)   NOT NULL COMMENT 'PENDING / PUBLISHED / REJECTED / DELETED',
  reject_reason   VARCHAR(255)  NULL,
  helpful_count   INT           NOT NULL DEFAULT 0,
  version         INT           NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  published_at    DATETIME(3)   NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_item_seq (item_id, seq),
  UNIQUE KEY uk_user_family_seq (user_id, family_id, seq) COMMENT '同一买家同一款主评、追评各一条',
  KEY idx_product_published (product_id, status, published_at),
  KEY idx_product_rating (product_id, status, rating),
  KEY idx_family_published (family_id, status, published_at),
  KEY idx_parent (parent_id),
  KEY idx_status_created (status, created_at),
  KEY idx_user (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '评价与追评';

CREATE TABLE review_revision (
  id          BIGINT        NOT NULL PRIMARY KEY,
  review_id   BIGINT        NOT NULL,
  rating      TINYINT       NULL,
  content     VARCHAR(4000) NOT NULL,
  item_id     BIGINT        NOT NULL COMMENT '触发更新的订单行',
  created_at  DATETIME(3)   NOT NULL,
  KEY idx_review (review_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '主评更新前的历史版本，只追加';

CREATE TABLE review_media (
  id          BIGINT       NOT NULL PRIMARY KEY,
  review_id   BIGINT       NOT NULL,
  object_key  VARCHAR(255) NOT NULL COMMENT '私有上传 key：review-upload/{userId}/{uploadId}',
  url         VARCHAR(512) NULL COMMENT '审核通过并转存到公开前缀后的地址',
  type        VARCHAR(16)  NOT NULL DEFAULT 'IMAGE',
  status      VARCHAR(16)  NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / DELETED',
  sort        INT          NOT NULL DEFAULT 0,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  KEY idx_review (review_id),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '评价图片，审核通过才展示';

CREATE TABLE review_reply (
  id           BIGINT        NOT NULL PRIMARY KEY,
  review_id    BIGINT        NOT NULL,
  seller_id    BIGINT        NOT NULL,
  operator_id  BIGINT        NOT NULL,
  content      VARCHAR(2000) NOT NULL,
  status       VARCHAR(16)   NOT NULL COMMENT 'PUBLISHED / DELETED',
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_review (review_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家回复（每条评价一条）';

CREATE TABLE review_moderation (
  id           BIGINT       NOT NULL PRIMARY KEY,
  review_id    BIGINT       NOT NULL,
  stage        VARCHAR(16)  NOT NULL COMMENT 'AUTO / MANUAL',
  result       VARCHAR(16)  NOT NULL COMMENT 'PASS / SUSPECT / REJECT',
  rule_codes   JSON         NOT NULL COMMENT '命中规则：PII / PROFANITY / LINK_AD / OFF_TOPIC / MEDIA …',
  rule_version VARCHAR(32)  NOT NULL,
  reason_code  VARCHAR(32)  NULL COMMENT '人工未通过原因',
  operator_id  BIGINT       NULL,
  created_at   DATETIME(3)  NOT NULL,
  KEY idx_review (review_id),
  KEY idx_queue (stage, result, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '审核记录，只追加（审核标准与星级无关的留痕）';

CREATE TABLE review_report (
  id           BIGINT       NOT NULL PRIMARY KEY,
  review_id    BIGINT       NOT NULL,
  reporter_id  BIGINT       NOT NULL,
  reason       VARCHAR(32)  NOT NULL,
  status       VARCHAR(16)  NOT NULL COMMENT 'OPEN / UPHELD / DISMISSED',
  created_at   DATETIME(3)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_review_reporter (review_id, reporter_id),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '评价举报';

CREATE TABLE review_stat (
  family_id     BIGINT       NOT NULL PRIMARY KEY,
  review_count  INT          NOT NULL DEFAULT 0,
  rating_sum    INT          NOT NULL DEFAULT 0,
  star_1 INT NOT NULL DEFAULT 0, star_2 INT NOT NULL DEFAULT 0, star_3 INT NOT NULL DEFAULT 0,
  star_4 INT NOT NULL DEFAULT 0, star_5 INT NOT NULL DEFAULT 0,
  media_count   INT          NOT NULL DEFAULT 0,
  updated_at    DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '评分汇总，只统计已发布的主评（每次状态变化按款重算）';

CREATE TABLE review_helpful_vote (
  review_id   BIGINT       NOT NULL,
  user_id     BIGINT       NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (review_id, user_id),
  KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '“有帮助”投票去重';

CREATE TABLE review_invite_optout (
  user_id     BIGINT       NOT NULL PRIMARY KEY,
  created_at  DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '不再邀请评价（邀评邮件的单独退出链接）';
