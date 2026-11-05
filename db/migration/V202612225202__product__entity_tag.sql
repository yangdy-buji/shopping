-- 归属：product。功能收尾 C（变更 iteration-5 #351–#353）：专题“模型扩展与打标”§5 商品侧实例标签、规则打标。
CREATE TABLE entity_tag (
  id              BIGINT        NOT NULL PRIMARY KEY,
  entity_type     VARCHAR(16)   NOT NULL COMMENT 'PRODUCT / OFFER',
  entity_id       BIGINT        NOT NULL,
  tag_code        VARCHAR(96)   NOT NULL,
  value           VARCHAR(512)  NOT NULL DEFAULT '' COMMENT 'BOOL 标签为空串；其他为值',
  source          VARCHAR(16)   NOT NULL COMMENT 'OPS / SELLER / SYSTEM / RULE',
  source_ref      VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '规则 ID、批次号等',
  effective_from  DATETIME(3)   NOT NULL,
  expire_at       DATETIME(3)   NULL     COMMENT '到期自动失效',
  created_by      BIGINT        NOT NULL,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_entity_tag (entity_type, entity_id, tag_code),
  KEY idx_tag (tag_code, entity_type),
  KEY idx_expire (expire_at),
  KEY idx_source (source, source_ref)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商品与商家商品的标签和扩展属性实例';

CREATE TABLE tag_rule (
  id              BIGINT        NOT NULL PRIMARY KEY,
  tag_code        VARCHAR(96)   NOT NULL,
  value           VARCHAR(512)  NOT NULL DEFAULT '',
  condition_json  JSON          NOT NULL COMMENT '{categoryIds, brandIds, compliance}',
  enabled         TINYINT(1)    NOT NULL DEFAULT 1,
  version         INT           NOT NULL DEFAULT 0,
  created_by      BIGINT        NOT NULL,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  KEY idx_code (tag_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '规则打标：按类目、品牌、合规属性自动打平台标';

-- 存量 cap_flags（#338 直接写的位）回填为标签，之后 cap_flags 只由标签物化。id 取小整数，与雪花 id 不重叠。
INSERT INTO entity_tag (id, entity_type, entity_id, tag_code, value, source, source_ref, effective_from, created_by, created_at, updated_at)
SELECT rn * 4 + b, 'OFFER', offer_id, code, '', 'OPS', 'migration', UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM (
    SELECT ROW_NUMBER() OVER (ORDER BY o.id, t.b) AS rn, o.id AS offer_id, t.b, t.code
      FROM offer o
      JOIN (SELECT 0 AS b, 'plat.no_search' AS code UNION ALL SELECT 1, 'plat.no_cart'
            UNION ALL SELECT 2, 'plat.not_sellable' UNION ALL SELECT 3, 'plat.hide_price') t
        ON (o.cap_flags >> t.b) & 1 = 1
  ) x;

UPDATE offer o
   SET o.tags = (SELECT JSON_OBJECTAGG(e.tag_code, e.value) FROM entity_tag e WHERE e.entity_type = 'OFFER' AND e.entity_id = o.id)
 WHERE o.cap_flags <> 0;
