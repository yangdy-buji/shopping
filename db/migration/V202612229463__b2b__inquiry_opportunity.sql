-- 归属：b2b。B2B 贸易站步 2（设计 22-B2B 贸易站 §5、§6.4）：采购商、询盘、商机、报价。
--   b2b_company / b2b_contact：公司与联系人。联系人姓名、邮箱、电话是 SecretCipher 密文；email_hash 是 HMAC（唯一，匿名化后置 NULL）。
--     公司名明文（后台列表用，匿名化时清空）；dedup_key 是规范化名称 + 企业邮箱域名的 HMAC，免费邮箱为 NULL、不参与去重。
--   b2b_contact_token：邮件链接令牌，只存 HMAC；30 分钟、一次性。
--   b2b_inquiry / b2b_inquiry_item / b2b_attachment：询盘（访客写的文字都是密文）、所选商品（按库里的标题快照）、附件（对象在私有前缀 b2b/attachment/）。
--   b2b_opportunity / b2b_opportunity_event：商机与时间线。chat_session_id 唯一：一个会话最多一条商机，24 小时之后的表单询盘另建且不占用它。
--   b2b_assign_rule / b2b_sales_rotation：按展示类目指定负责人；轮转记录，staff_id = 0 的一行是串行化用的锁行。
--   b2b_quote / b2b_quote_line：报价（T7 使用）。每个版本一行、各有报价号；contact_id 是报价发给谁，买家只能看发给自己的。
-- id 为雪花 id（应用生成）。时间一律 UTC DATETIME(3)。密文列：BLOB / VARBINARY。乐观锁列 version，条件更新影响 0 行即冲突。
CREATE TABLE b2b_company (
  id             BIGINT        NOT NULL COMMENT '雪花 id',
  name           VARCHAR(160)  NOT NULL COMMENT '公司名（匿名化后为空串）',
  market         VARCHAR(120)  NULL COMMENT '国家 / 市场',
  website        VARCHAR(255)  NULL,
  scale_note     VARCHAR(300)  NULL COMMENT '规模备注（后台填写）',
  dedup_key      CHAR(64)      NULL COMMENT '去重键 HMAC（规范化名称 + 企业邮箱域名）；免费邮箱或已匿名化为 NULL',
  anonymized_at  DATETIME(3)   NULL,
  version        INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_company_dedup (dedup_key),
  KEY idx_b2b_company_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 采购商公司';

CREATE TABLE b2b_contact (
  id                BIGINT          NOT NULL COMMENT '雪花 id（采购商会话的主体）',
  company_id        BIGINT          NOT NULL COMMENT 'b2b_company.id（不建外键）',
  email_hash        CHAR(64)        NULL COMMENT '规范化邮箱的 HMAC；匿名化后为 NULL',
  email_cipher      VARBINARY(512)  NULL COMMENT '邮箱密文；匿名化后为 NULL',
  name_cipher       VARBINARY(512)  NULL COMMENT '姓名密文；匿名化后为 NULL',
  phone_cipher      VARBINARY(512)  NULL COMMENT '电话密文',
  market            VARCHAR(120)    NULL COMMENT '本人填写的市场',
  language          CHAR(2)         NOT NULL COMMENT 'en / zh',
  status            VARCHAR(16)     NOT NULL COMMENT 'UNVERIFIED / ACTIVE / ANONYMIZED',
  consent_version   VARCHAR(32)     NULL COMMENT '首次同意的文案版本',
  consent_at        DATETIME(3)     NULL,
  verified_at       DATETIME(3)     NULL COMMENT '第一次打开邮件链接的时间',
  last_activity_at  DATETIME(3)     NOT NULL COMMENT '最后往来时间（留存从它起算）',
  anonymized_at     DATETIME(3)     NULL,
  version           INT             NOT NULL DEFAULT 0,
  created_at        DATETIME(3)     NOT NULL,
  updated_at        DATETIME(3)     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_contact_email (email_hash),
  KEY idx_b2b_contact_company (company_id),
  KEY idx_b2b_contact_retention (status, last_activity_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 采购商联系人';

CREATE TABLE b2b_contact_token (
  id          BIGINT       NOT NULL COMMENT '雪花 id',
  contact_id  BIGINT       NOT NULL,
  purpose     VARCHAR(24)  NOT NULL COMMENT 'LOGIN / INQUIRY_CONFIRM',
  token_hash  CHAR(64)     NOT NULL COMMENT '令牌的 HMAC；原文只在邮件里',
  expires_at  DATETIME(3)  NOT NULL,
  used_at     DATETIME(3)  NULL COMMENT '消费时间；一次性',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_contact_token (token_hash),
  KEY idx_b2b_contact_token_contact (contact_id, purpose, created_at),
  KEY idx_b2b_contact_token_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 邮件链接令牌';

CREATE TABLE b2b_inquiry (
  id                    BIGINT        NOT NULL COMMENT '雪花 id',
  inquiry_no            VARCHAR(20)   NOT NULL COMMENT 'IQ + 36 进制，唯一',
  request_id            VARCHAR(64)   NOT NULL COMMENT '幂等键，唯一',
  request_fingerprint   CHAR(64)      NULL COMMENT '提交内容的 HMAC：同一幂等键换了内容即拒绝；匿名化后为 NULL',
  contact_id            BIGINT        NOT NULL,
  company_id            BIGINT        NOT NULL,
  opportunity_id        BIGINT        NOT NULL COMMENT '所属商机；商机合并时改指保留的一条',
  source                VARCHAR(16)   NOT NULL COMMENT 'FORM / CHAT / MANUAL',
  type                  VARCHAR(24)   NOT NULL COMMENT 'WHOLESALE / CUSTOM_OEM / RETAIL_CHANNEL / DISTRIBUTION / SUPPLIER_BRAND / OTHER',
  market                VARCHAR(120)  NOT NULL COMMENT '目标市场',
  quantity_note_cipher  BLOB          NULL COMMENT '数量说明密文',
  message_cipher        MEDIUMBLOB    NULL COMMENT '留言密文',
  product_note_cipher   BLOB          NULL COMMENT '产品说明密文（未发布的所选商品也记在这里）',
  contact_diff_cipher   BLOB          NULL COMMENT '表单与联系人资料不同的字段（JSON 密文）；不覆盖资料，由业务员处理',
  language              CHAR(2)       NOT NULL COMMENT 'en / zh',
  source_page           VARCHAR(500)  NULL COMMENT '来源页路径（去掉查询串与片段）',
  utm                   JSON          NULL COMMENT '{source, medium, campaign, term, content}',
  chat_session_id       BIGINT        NULL COMMENT 'chat 域会话 id（不建外键）',
  submitted_signed_in   TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 联系人本人登录后提交；0 = 没登录，邮箱是表单填的，可能是别人',
  consent_version       VARCHAR(32)   NULL COMMENT '本次同意的文案版本',
  consent_at            DATETIME(3)   NULL,
  anonymized_at         DATETIME(3)   NULL,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_inquiry_no (inquiry_no),
  UNIQUE KEY uk_b2b_inquiry_request (request_id),
  KEY idx_b2b_inquiry_contact (contact_id, created_at),
  KEY idx_b2b_inquiry_opportunity (opportunity_id),
  KEY idx_b2b_inquiry_chat (chat_session_id),
  KEY idx_b2b_inquiry_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 询盘';

CREATE TABLE b2b_inquiry_item (
  id             BIGINT        NOT NULL COMMENT '雪花 id',
  inquiry_id     BIGINT        NOT NULL,
  sort           INT           NOT NULL,
  listing_id     BIGINT        NOT NULL COMMENT 'b2b_listing.id',
  category_id    BIGINT        NOT NULL COMMENT '提交时的展示类目（后台筛选用）',
  slug           VARCHAR(96)   NOT NULL,
  ref_no         VARCHAR(32)   NOT NULL,
  title          JSON          NOT NULL COMMENT '提交时的双语标题快照 {en, zh}',
  quantity_note  VARCHAR(200)  NULL COMMENT '数量说明（后台填写）',
  created_at     DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_inquiry_item (inquiry_id, sort),
  KEY idx_b2b_inquiry_item_category (category_id, inquiry_id),
  KEY idx_b2b_inquiry_item_listing (listing_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 询盘所选商品';

CREATE TABLE b2b_attachment (
  id                 BIGINT           NOT NULL COMMENT '雪花 id',
  upload_token_hash  CHAR(64)         NOT NULL COMMENT '上传令牌的 HMAC；原文只给上传者',
  inquiry_id         BIGINT           NULL COMMENT '被哪条询盘引用；未引用为 NULL，24 小时后清理',
  object_key         VARCHAR(255)     NOT NULL COMMENT '对象键（私有前缀 b2b/attachment/）',
  file_name_cipher   VARBINARY(1024)  NULL COMMENT '文件名密文；匿名化后为 NULL',
  content_type       VARCHAR(100)     NOT NULL COMMENT '按内容判定',
  size_bytes         BIGINT           NOT NULL,
  ip_hash            CHAR(64)         NULL COMMENT '上传来源 IP 的 HMAC，只用于未引用附件的个数上限；引用后清空',
  purge_at           DATETIME(3)      NULL COMMENT '清理任务最近一次认领的时间；认领后不能再引用',
  purge_attempts     INT              NOT NULL DEFAULT 0 COMMENT '清理认领次数；删对象失败按次数退避再试',
  bound_at           DATETIME(3)      NULL,
  deleted_at         DATETIME(3)      NULL COMMENT '匿名化删除对象的时间',
  created_at         DATETIME(3)      NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_attachment_token (upload_token_hash),
  UNIQUE KEY uk_b2b_attachment_key (object_key),
  KEY idx_b2b_attachment_inquiry (inquiry_id, created_at),
  KEY idx_b2b_attachment_ip (ip_hash, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 询盘附件';

CREATE TABLE b2b_opportunity (
  id                        BIGINT        NOT NULL COMMENT '雪花 id',
  opportunity_no            VARCHAR(20)   NOT NULL COMMENT 'OP + 36 进制，唯一',
  contact_id                BIGINT        NOT NULL,
  company_id                BIGINT        NOT NULL,
  status                    VARCHAR(16)   NOT NULL COMMENT 'NEW / FOLLOWING / QUOTED / SAMPLING / NEGOTIATING / WON / LOST / INVALID',
  queue                     VARCHAR(8)    NOT NULL COMMENT 'SALES / OTHER（供应商或品牌合作、其他：不进销售漏斗）',
  type                      VARCHAR(24)   NOT NULL COMMENT '首条询盘的类型',
  owner_id                  BIGINT        NULL COMMENT '负责人（员工 id）；未分派为 NULL',
  source                    VARCHAR(16)   NOT NULL COMMENT 'FORM / CHAT / MANUAL',
  market                    VARCHAR(120)  NOT NULL,
  category_id               BIGINT        NULL COMMENT '首个所选商品的展示类目；没选商品为 NULL',
  next_follow_at            DATETIME(3)   NULL COMMENT '下次跟进时间',
  first_followed_at         DATETIME(3)   NULL COMMENT '首次跟进时间',
  follow_reminded_for       DATETIME(3)   NULL COMMENT '已经提醒过的 next_follow_at（每次到期只提醒一次）',
  first_follow_reminded_at  DATETIME(3)   NULL COMMENT '“还没有首次跟进”的提醒时间（只提醒一次）',
  chat_session_id           BIGINT        NULL COMMENT 'chat 域会话 id；一个会话最多一条商机',
  merged_into               BIGINT        NULL COMMENT '被合并到哪条商机；非空时没有任何动作',
  close_reason              VARCHAR(500)  NULL COMMENT 'LOST / INVALID 的原因',
  closed_at                 DATETIME(3)   NULL,
  last_activity_at          DATETIME(3)   NOT NULL COMMENT '最后往来时间',
  version                   INT           NOT NULL DEFAULT 0,
  created_at                DATETIME(3)   NOT NULL,
  updated_at                DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_opportunity_no (opportunity_no),
  UNIQUE KEY uk_b2b_opportunity_chat (chat_session_id),
  KEY idx_b2b_opportunity_status (status, queue, created_at),
  KEY idx_b2b_opportunity_owner (owner_id, status, next_follow_at),
  KEY idx_b2b_opportunity_follow (next_follow_at, status),
  KEY idx_b2b_opportunity_category (category_id, status),
  KEY idx_b2b_opportunity_market (market, status),
  KEY idx_b2b_opportunity_source (source, status),
  KEY idx_b2b_opportunity_contact (contact_id),
  KEY idx_b2b_opportunity_company (company_id),
  KEY idx_b2b_opportunity_merged (merged_into),
  KEY idx_b2b_opportunity_activity (last_activity_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 商机';

CREATE TABLE b2b_opportunity_event (
  id                     BIGINT       NOT NULL COMMENT '雪花 id',
  opportunity_id         BIGINT       NOT NULL COMMENT '所属商机；合并时改指保留的一条',
  origin_opportunity_id  BIGINT       NULL COMMENT '合并前所属的商机；没合并过为 NULL',
  type                   VARCHAR(24)  NOT NULL COMMENT 'INQUIRY / ASSIGNED / STATUS / NOTE / FOLLOW_UP / QUOTE / EMAIL / CHAT_SUMMARY / MERGED …',
  actor_type             VARCHAR(8)   NOT NULL COMMENT 'SYSTEM / BUYER / STAFF',
  actor_id               BIGINT       NULL COMMENT '员工 id 或联系人 id',
  ref_id                 BIGINT       NULL COMMENT '关联对象 id（询盘、报价等）',
  from_status            VARCHAR(16)  NULL,
  to_status              VARCHAR(16)  NULL,
  meta                   JSON         NULL COMMENT '不含个人信息的附加信息',
  note_cipher            MEDIUMBLOB   NULL COMMENT '备注、总结等文字的密文；内部可见',
  created_at             DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  KEY idx_b2b_opportunity_event (opportunity_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 商机时间线';

CREATE TABLE b2b_assign_rule (
  category_id  BIGINT       NOT NULL COMMENT 'b2b_category.id',
  staff_id     BIGINT       NOT NULL COMMENT '负责人（员工 id）',
  updated_by   BIGINT       NOT NULL DEFAULT 0,
  created_at   DATETIME(3)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (category_id),
  KEY idx_b2b_assign_rule_staff (staff_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 商机分派规则（按展示类目）';

CREATE TABLE b2b_sales_rotation (
  staff_id          BIGINT       NOT NULL COMMENT '员工 id；0 = 锁行',
  last_assigned_at  DATETIME(3)  NOT NULL COMMENT '最近一次轮到的时间（严格递增）',
  PRIMARY KEY (staff_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 商机轮转';

INSERT INTO b2b_sales_rotation (staff_id, last_assigned_at) VALUES (0, UTC_TIMESTAMP(3));

CREATE TABLE b2b_quote (
  id              BIGINT         NOT NULL COMMENT '雪花 id',
  quote_no        VARCHAR(20)    NOT NULL COMMENT 'QT + 36 进制，唯一（每个版本一个号）',
  opportunity_id  BIGINT         NOT NULL,
  contact_id      BIGINT         NOT NULL COMMENT '报价发给谁；买家只能看发给自己的',
  version_no      INT            NOT NULL COMMENT '商机内的版本号，从 1 起',
  status          VARCHAR(16)    NOT NULL COMMENT 'DRAFT / SENT',
  currency        CHAR(3)        NOT NULL,
  total           DECIMAL(18,2)  NOT NULL DEFAULT 0 COMMENT '各行小计之和（后端算）',
  trade_terms     VARCHAR(80)    NULL COMMENT '贸易术语',
  valid_until     DATE           NULL COMMENT '有效期（业务日）',
  lead_time       VARCHAR(200)   NULL COMMENT '交期',
  payment_terms   VARCHAR(300)   NULL COMMENT '付款条款',
  remark          VARCHAR(1000)  NULL,
  language        CHAR(2)        NOT NULL COMMENT 'PDF 语言 en / zh',
  pdf_key         VARCHAR(255)   NULL COMMENT '发送时生成的 PDF 对象键（私有）',
  sent_by         BIGINT         NULL,
  sent_at         DATETIME(3)    NULL COMMENT '发送后锁定',
  version         INT            NOT NULL DEFAULT 0,
  created_by      BIGINT         NOT NULL DEFAULT 0,
  updated_by      BIGINT         NOT NULL DEFAULT 0,
  created_at      DATETIME(3)    NOT NULL,
  updated_at      DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_quote_no (quote_no),
  UNIQUE KEY uk_b2b_quote_version (opportunity_id, version_no),
  KEY idx_b2b_quote_contact (contact_id, opportunity_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 报价';

CREATE TABLE b2b_quote_line (
  id          BIGINT         NOT NULL COMMENT '雪花 id',
  quote_id    BIGINT         NOT NULL,
  sort        INT            NOT NULL,
  listing_id  BIGINT         NULL COMMENT 'b2b_listing.id；手填的行为 NULL',
  ref_no      VARCHAR(32)    NULL,
  title       VARCHAR(300)   NOT NULL,
  quantity    BIGINT         NOT NULL COMMENT '正整数',
  unit        VARCHAR(20)    NULL,
  unit_price  DECIMAL(18,2)  NOT NULL,
  line_total  DECIMAL(18,2)  NOT NULL,
  created_at  DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_quote_line (quote_id, sort)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 报价明细';
