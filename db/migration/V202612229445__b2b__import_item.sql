-- 归属：b2b。B2B 贸易站步 1 T6：站点现有商品的一次性导入（设计 22-B2B 贸易站 §4.4）。
-- 导入器记下“上次导入写进去的内容”的哈希：重跑时内容没变就不动（不升版本、不标待发布）；库里当前内容与记录不符说明后台人工改过，默认不覆盖。
--   item_type：LISTING（item_key = 参考编号）/ CATEGORY（slug）/ KB（文章编码）/ IMAGE（图片内容 sha256，object_key = 上传后的对象键，重跑不重复上传）。
CREATE TABLE b2b_import_item (
  item_type     VARCHAR(16)   NOT NULL COMMENT 'LISTING / CATEGORY / KB / IMAGE',
  item_key      VARCHAR(128)  NOT NULL COMMENT '参考编号、类目 slug、文章编码或图片 sha256',
  content_hash  CHAR(64)      NOT NULL COMMENT '上次导入写入内容的规范化 SHA-256；IMAGE 为图片 sha256 本身',
  object_key    VARCHAR(255)  NULL COMMENT 'IMAGE：上传后的对象键',
  created_at    DATETIME(3)   NOT NULL,
  updated_at    DATETIME(3)   NOT NULL,
  PRIMARY KEY (item_type, item_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 站点导入记录（内容哈希，用于重跑判定与人工改动检测）';
