-- 归属：user。统一标记第 1 期（变更 iteration-5 #1056）：会员标实例。定义在 ext_definition（适用对象含 USER）。
-- 购买限制直接读本表（唯一键前缀 user_id），撤标立即生效，不经缓存。
CREATE TABLE user_tag (
  id              BIGINT        NOT NULL PRIMARY KEY,
  user_id         BIGINT        NOT NULL,
  tag_code        VARCHAR(96)   NOT NULL,
  value           VARCHAR(512)  NOT NULL DEFAULT '' COMMENT 'BOOL 标签为空串；其他为值',
  source          VARCHAR(16)   NOT NULL COMMENT 'OPS / SYSTEM',
  source_ref      VARCHAR(64)   NOT NULL DEFAULT '',
  effective_from  DATETIME(3)   NOT NULL,
  expire_at       DATETIME(3)   NULL     COMMENT '到期后读取时即视为没有',
  created_by      BIGINT        NOT NULL,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_user_tag (user_id, tag_code),
  KEY idx_tag (tag_code, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '会员标签实例';

INSERT IGNORE INTO data_inventory (id, module, table_name, field_name, category, is_sensitive, retention, deletion_method, legal_hold_applicable, handler, retained_reason, created_at) VALUES
  (6004, 'user', 'user_tag', 'tag_code,value', 'IDENTIFIER', 0, 'until account closure', 'DELETE', 1, 'user', NULL, UTC_TIMESTAMP(3));
