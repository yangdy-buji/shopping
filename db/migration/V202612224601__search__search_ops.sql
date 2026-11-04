-- 归属：search。迭代 6 波次 3 切片 U2 搜索运营（搜索与导购“表结构”，变更 iteration-5 #220–#239）。
-- search_query_stat 不含 buyer_id；疑似个人信息的查询词在写入前丢弃。
CREATE TABLE search_synonym (
  id         BIGINT       NOT NULL PRIMARY KEY,
  terms      VARCHAR(512) NOT NULL COMMENT '逗号分隔的等价词（已规范化），如 tumbler, travel mug',
  status     VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / OFFLINE',
  version    INT          NOT NULL DEFAULT 0,
  updated_by BIGINT       NOT NULL,
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_terms (terms)
) COMMENT='搜索同义词：下次建索引时写入分析器';

CREATE TABLE search_term_rule (
  id         BIGINT       NOT NULL PRIMARY KEY,
  query      VARCHAR(128) NOT NULL COMMENT '归一化后的查询词',
  action     VARCHAR(16)  NOT NULL COMMENT 'PIN / BOOST / BURY / REDIRECT / BLOCK',
  payload    JSON         NOT NULL COMMENT 'PIN {productIds}；BLOCK {productIds,familyIds} 或 {}；REDIRECT {url}；BOOST、BURY {field,value,factor}',
  start_at   DATETIME(3)  NULL,
  end_at     DATETIME(3)  NULL,
  status     VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / OFFLINE',
  version    INT          NOT NULL DEFAULT 0,
  updated_by BIGINT       NOT NULL,
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  KEY idx_query (query, status)
) COMMENT='搜索词干预';

CREATE TABLE hot_search_term (
  id         BIGINT       NOT NULL PRIMARY KEY,
  term       VARCHAR(128) NOT NULL,
  source     VARCHAR(16)  NOT NULL COMMENT 'MANUAL / STAT',
  sort       INT          NOT NULL,
  start_at   DATETIME(3)  NULL,
  end_at     DATETIME(3)  NULL,
  status     VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / OFFLINE；运营下线的 STAT 词重算时不恢复',
  version    INT          NOT NULL DEFAULT 0,
  updated_by BIGINT       NOT NULL DEFAULT 0,
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_term (term)
) COMMENT='热搜词：运营配置 + 按天统计合成';

CREATE TABLE search_suggest_term (
  id                 BIGINT       NOT NULL PRIMARY KEY,
  term               VARCHAR(128) NOT NULL,
  action             VARCHAR(16)  NOT NULL COMMENT 'ADD 增加联想词 / HIDE 隐藏联想词',
  target_category_id BIGINT       NULL COMMENT '可直达的前台类目',
  weight             INT          NOT NULL DEFAULT 100,
  status             VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / OFFLINE',
  version            INT          NOT NULL DEFAULT 0,
  updated_by         BIGINT       NOT NULL,
  created_at         DATETIME(3)  NOT NULL,
  updated_at         DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_term (term)
) COMMENT='联想词干预（设计：运营配置的干预词）';

CREATE TABLE search_query_stat (
  biz_date          DATE         NOT NULL COMMENT '业务日（America/Los_Angeles）',
  query             VARCHAR(128) NOT NULL COMMENT '归一化后的查询词',
  search_count      INT          NOT NULL DEFAULT 0,
  zero_result_count INT          NOT NULL DEFAULT 0,
  click_count       INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (biz_date, query),
  KEY idx_zero (biz_date, zero_result_count)
) COMMENT='查询统计：按天汇总，不含 buyer_id';

CREATE TABLE sitemap_entry (
  family_id  BIGINT       NOT NULL PRIMARY KEY COMMENT '款：sitemap 按款一条',
  slug       VARCHAR(160) NOT NULL,
  state      VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / RETIRED（保留 90 天）',
  lastmod    DATETIME(3)  NOT NULL,
  retired_at DATETIME(3)  NULL,
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  KEY idx_state (state, retired_at)
) COMMENT='sitemap 款页条目（事件增量维护）';

-- 原映射内置的静态同义词迁入表
INSERT INTO search_synonym (id, terms, status, version, updated_by, created_at, updated_at)
VALUES (1, 'tumbler, travel mug', 'ACTIVE', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
