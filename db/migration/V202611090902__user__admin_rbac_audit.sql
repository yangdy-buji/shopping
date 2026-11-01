-- 归属：user（员工账号、权限点、角色、审计）。一期自营团队与平台运营都用 admin_account 登录（设计变更 iteration-1 #3）。
CREATE TABLE admin_account (
  id             BIGINT         NOT NULL PRIMARY KEY,
  login_email    VARCHAR(254)   NOT NULL,
  password_hash  VARCHAR(128)   NOT NULL COMMENT 'argon2id',
  name           VARCHAR(64)    NOT NULL,
  idp_subject    VARCHAR(128)   NULL COMMENT '二期企业 SSO',
  mfa_secret_enc VARBINARY(256) NULL COMMENT 'TOTP 密钥（AES-GCM，AWS 阶段改 KMS）；为空表示下次登录须先绑定',
  must_change_password TINYINT  NOT NULL DEFAULT 1 COMMENT '管理员创建的初始密码，首次登录后须修改',
  status         VARCHAR(16)    NOT NULL COMMENT 'ACTIVE / DISABLED',
  last_login_at  DATETIME(3)    NULL,
  version        INT            NOT NULL DEFAULT 0,
  created_at     DATETIME(3)    NOT NULL,
  updated_at     DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_login_email (login_email)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '员工账号（自营团队与平台运营）';

CREATE TABLE permission (
  code      VARCHAR(64) NOT NULL PRIMARY KEY COMMENT '如 product:offer、system:account',
  scope     VARCHAR(16) NOT NULL COMMENT 'ADMIN / SELLER',
  name      VARCHAR(64) NOT NULL,
  `sensitive` TINYINT   NOT NULL DEFAULT 0 COMMENT '敏感权限：操作必写审计（SENSITIVE 是 MySQL 保留字，须加反引号）'
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '权限点目录，随代码发布（启动时同步）';

CREATE TABLE admin_role (
  id          BIGINT      NOT NULL PRIMARY KEY,
  name        VARCHAR(64) NOT NULL,
  permissions JSON        NOT NULL COMMENT '权限点 code 列表；["*"] 为全部',
  preset      TINYINT     NOT NULL DEFAULT 0,
  version     INT         NOT NULL DEFAULT 0,
  created_at  DATETIME(3) NOT NULL,
  updated_at  DATETIME(3) NOT NULL,
  UNIQUE KEY uk_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '员工角色';

CREATE TABLE admin_account_role (
  account_id BIGINT NOT NULL,
  role_id    BIGINT NOT NULL,
  PRIMARY KEY (account_id, role_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE operation_log (
  id           BIGINT       NOT NULL PRIMARY KEY,
  account_type VARCHAR(16)  NOT NULL COMMENT 'ADMIN / SELLER_STAFF / SYSTEM',
  account_id   BIGINT       NOT NULL,
  seller_id    BIGINT       NULL,
  action       VARCHAR(64)  NOT NULL,
  target_type  VARCHAR(32)  NOT NULL,
  target_id    VARCHAR(64)  NOT NULL,
  detail       JSON         NULL COMMENT '变更前后的关键字段，个人信息脱敏',
  reason       VARCHAR(255) NULL,
  ip           VARCHAR(45)  NULL,
  user_agent   VARCHAR(512) NULL,
  request_id   VARCHAR(64)  NULL,
  created_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_request (request_id),
  KEY idx_account (account_type, account_id, created_at),
  KEY idx_target (target_type, target_id),
  KEY idx_action (action, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '敏感操作审计，只追加';

-- 预置角色（菜单分组与角色见“管理后台（一期）”）；权限点由应用启动时同步到 permission
INSERT INTO admin_role (id, name, permissions, preset, created_at, updated_at) VALUES
  (1, '管理员', JSON_ARRAY('*'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2, '自营运营', JSON_ARRAY('product:category', 'product:offer', 'product:price', 'product:review',
      'inventory:adjust', 'listing:submission', 'cms:home'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3, '仓库', JSON_ARRAY('inventory:adjust', 'fulfillment:ship'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4, '客服', JSON_ARRAY('trade:order:read', 'aftersale:handle', 'cs:case', 'user:read'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5, '财务', JSON_ARRAY('trade:order:read', 'settlement:read'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (6, '合规', JSON_ARRAY('product:review', 'privacy:handle', 'system:audit'), 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
