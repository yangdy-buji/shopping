-- 归属：b2b。B2B 贸易站步 1 T5（设计 22-B2B 贸易站 §4.3，b2b-#6）：发布记录与快照版本分开。
--   snapshot_version：这次发布让站点显示的快照版本（回滚时等于旧快照的版本，多条记录可以相同）；上线确认按它比对。
--   catalog_version 仍是每条记录自己的唯一标识（run-{id}），不再是快照版本——建记录时内容哈希还没算出来，回滚也不产生新快照。
--   request_generation：构建读取时的变更计数；b2b_publish_request.generation：每次内容变更加一，发布成功后计数没变才清 dirty。
--   status 取值：BUILDING / WAITING_LIVE / LIVE / FAILED / SKIPPED（列注释是初稿的写法，改注释会被当成改列定义，以这里为准）。
ALTER TABLE b2b_publish_run
  ADD COLUMN snapshot_version VARCHAR(40) NULL COMMENT '让站点显示的快照版本；还没有上传快照的为 NULL',
  ADD COLUMN request_generation BIGINT NULL COMMENT '构建读取时的变更计数；还没读取的为 NULL',
  ADD KEY idx_b2b_publish_run_snapshot (snapshot_version);

ALTER TABLE b2b_publish_request
  ADD COLUMN generation BIGINT NOT NULL DEFAULT 0 COMMENT '内容变更计数';
