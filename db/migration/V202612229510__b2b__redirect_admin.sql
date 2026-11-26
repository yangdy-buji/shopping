-- 归属：b2b。站点跳转的写入（设计 22-B2B 贸易站 §4.1，b2b-#42）：商品下架时自动写 301（旧商品页 → 所属类目页），后台可手工增删查。
--   kind：AUTO = 下架时自动写，MANUAL = 后台手工；已有的行（步 1 只读、没有写入入口）按 MANUAL。
--   created_by：写入的员工 id（产品封禁自动下架为 0）；updated_at：最近一次改落点（下架覆盖、改指类目页）。
ALTER TABLE b2b_redirect
  ADD COLUMN kind        VARCHAR(16)  NOT NULL DEFAULT 'MANUAL' COMMENT 'AUTO 下架自动写 / MANUAL 后台手工' AFTER to_path,
  ADD COLUMN created_by  BIGINT       NOT NULL DEFAULT 0 COMMENT '写入的员工 id；系统为 0' AFTER kind,
  ADD COLUMN updated_at  DATETIME(3)  NULL COMMENT '最近一次改落点' AFTER created_at;
