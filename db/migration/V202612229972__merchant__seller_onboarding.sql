-- 归属：merchant。商家入驻与商家账号（用户、商家与权限 §商家，变更 iteration-5 #1065）。
-- seller.status 增加 ONBOARDING（已邀请，资料未通过；不能经营）。
CREATE TABLE seller_application (
  id              BIGINT         NOT NULL PRIMARY KEY,
  seller_id       BIGINT         NOT NULL,
  kind            VARCHAR(16)    NOT NULL COMMENT 'ONBOARDING 入驻 / CHANGE 资料变更',
  status          VARCHAR(16)    NOT NULL COMMENT 'SUBMITTED 待审核 / APPROVED / REJECTED',
  pending_seller  BIGINT GENERATED ALWAYS AS (IF(status = 'SUBMITTED', seller_id, NULL)) STORED COMMENT '每个商家同时只有一条待审核',
  legal_name      VARCHAR(255)   NOT NULL COMMENT '主体名称',
  shop_name       VARCHAR(128)   NOT NULL,
  business_type   VARCHAR(16)    NOT NULL COMMENT 'COMPANY / INDIVIDUAL',
  registration_no VARCHAR(32)    NULL COMMENT '统一社会信用代码 / EIN；美国个人经营者可空，不收社会安全号',
  categories      VARCHAR(500)   NOT NULL COMMENT '主营类目说明',
  profile_enc     VARBINARY(8000) NOT NULL COMMENT '联系人、地址与收款账户（AES-GCM 加密的 JSON）',
  documents       JSON           NOT NULL COMMENT '资质材料：类型、对象 key（私有）、原文件名',
  submitted_by    BIGINT         NOT NULL COMMENT 'seller_staff.id',
  submitted_at    DATETIME(3)    NOT NULL,
  reviewed_by     BIGINT         NULL COMMENT 'admin_account.id',
  reviewed_at     DATETIME(3)    NULL,
  review_note     VARCHAR(500)   NULL COMMENT '退回原因，商家可见',
  UNIQUE KEY uk_pending (pending_seller),
  KEY idx_seller (seller_id, id),
  KEY idx_status (status, submitted_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家入驻与资料变更申请，保留历史';

CREATE TABLE seller_staff (
  id             BIGINT       NOT NULL PRIMARY KEY,
  seller_id      BIGINT       NOT NULL,
  login_email    VARCHAR(254) NULL COMMENT '小写；取消邀请后清空，邮箱可再次使用',
  name           VARCHAR(64)  NOT NULL,
  role           VARCHAR(16)  NOT NULL COMMENT 'OWNER 店长 / PRODUCT 商品运营 / SERVICE 订单客服 / WAREHOUSE 仓库发货',
  status         VARCHAR(16)  NOT NULL COMMENT 'INVITED / ACTIVE / DISABLED',
  session_epoch  INT          NOT NULL DEFAULT 0 COMMENT '停用时加 1，旧会话全部失效',
  last_login_at  DATETIME(3)  NULL,
  version        INT          NOT NULL DEFAULT 0,
  created_at     DATETIME(3)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_login_email (login_email),
  KEY idx_seller (seller_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家员工（邮箱验证码登录）';
