-- 首页楼层（搜索与导购“表结构”home_config，CMS 简版）：一行一个楼层；web-admin 维护、web-buyer 读取并缓存 60 秒
CREATE TABLE home_config (
  id          BIGINT       NOT NULL PRIMARY KEY,
  page        VARCHAR(32)  NOT NULL DEFAULT 'HOME' COMMENT 'HOME / CATEGORY_LANDING',
  floor_type  VARCHAR(32)  NOT NULL COMMENT 'BANNER / CATEGORY_ENTRY / PRODUCT_LIST / RECENTLY_VIEWED / COUPON_ENTRY',
  title       VARCHAR(128) NULL,
  content     JSON         NOT NULL COMMENT 'BANNER: {items:[{image,alt,link}]}；CATEGORY_ENTRY: {categoryIds}；PRODUCT_LIST: {productIds} 或 {query,limit}',
  sort        INT          NOT NULL,
  start_at    DATETIME(3)  NULL,
  end_at      DATETIME(3)  NULL,
  status      VARCHAR(16)  NOT NULL COMMENT 'DRAFT / PUBLISHED / OFFLINE',
  version     INT          NOT NULL DEFAULT 0,
  updated_by  BIGINT       NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  KEY idx_page (page, status, sort)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
