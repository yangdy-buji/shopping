-- 归属：b2b。B2B 贸易站步 1 T5 复审（设计 22-B2B 贸易站 §4.3，b2b-#7）：封禁产品的强制发布、回滚不被自动撤销、部署钩子重试。
--   b2b_publish_run_product：这条记录的快照涉及的产品（不进对外 JSON）；封禁联动与回滚前核对用。按 snapshot_version 取并集。
--   latest_at：latest.json 已切到这条记录的快照；之后只重试部署钩子，不再从库里重建。hook_attempts / next_hook_at：钩子已试次数与下次时间。
--   waiting_at：进入等待上线的时间（上线超时从它算）；rehooked：超时前已自动补触发过一次构建。
--   db_sha256：回滚执行时库里内容的哈希；站点停在回滚版本期间，自动发布算出的内容与它相同就跳过。
--   b2b_publish_request.force_reason：非空 = 强制发布（产品封禁），与 dirty 一起按 generation 清除。
CREATE TABLE b2b_publish_run_product (
  run_id      BIGINT       NOT NULL,
  product_id  BIGINT       NOT NULL COMMENT 'product 域的产品 id（不建外键）',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (run_id, product_id),
  KEY idx_b2b_publish_run_product_pid (product_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 站点快照涉及的产品';

ALTER TABLE b2b_publish_run
  ADD COLUMN latest_at DATETIME(3) NULL COMMENT 'latest.json 切到本快照的时间；没切为 NULL',
  ADD COLUMN hook_attempts INT NOT NULL DEFAULT 0 COMMENT '部署钩子已试次数',
  ADD COLUMN next_hook_at DATETIME(3) NULL COMMENT '下次试部署钩子的时间；不用再试为 NULL',
  ADD COLUMN waiting_at DATETIME(3) NULL COMMENT '进入等待上线（或补触发构建）的时间',
  ADD COLUMN rehooked TINYINT NOT NULL DEFAULT 0 COMMENT '1 = 超时前已自动补触发过构建',
  ADD COLUMN db_sha256 CHAR(64) NULL COMMENT '回滚执行时库里内容的哈希；非回滚或算不出为 NULL',
  ADD KEY idx_b2b_publish_run_latest (latest_at);

ALTER TABLE b2b_publish_request
  ADD COLUMN force_reason VARCHAR(64) NULL COMMENT '强制发布的原因（产品封禁）；没有为 NULL';
