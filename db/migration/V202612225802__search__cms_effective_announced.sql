-- 归属：search（内容管理子模块）。定时生效的版本到点再通告一次（变更 iteration-5 #526）：买家站缓存失效、Terms 条款版本更新。
ALTER TABLE cms_page_version
  ADD COLUMN effective_announced_at DATETIME(3) NULL COMMENT '已生效并通告的时间；为空且已到 effective_at 的由 search.cms-effective-sweep 通告' AFTER effective_at;

UPDATE cms_page_version SET effective_announced_at = UTC_TIMESTAMP(3)
 WHERE status = 'PUBLISHED' AND effective_at <= UTC_TIMESTAMP(3);
