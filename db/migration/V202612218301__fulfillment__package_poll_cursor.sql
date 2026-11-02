-- 归属：fulfillment（履约“轨迹驱动”兜底轮询、“丢件判定与找回”；全面 review 缺陷修复）。
-- 兜底轮询原先把 last_track_at 写成轮询时间，使“最近 N 天无新轨迹”的丢件判定永远不成立；
-- 轮询时间改记 last_polled_at（轮询游标，按它升序轮转，查询失败的包裹也推进，避免卡住批次），last_track_at 只随轨迹事件时间推进。
ALTER TABLE package
  ADD COLUMN last_polled_at DATETIME(3) NULL COMMENT '兜底轮询最近一次查询时间（轮询游标，不代表有新轨迹）' AFTER last_track_at,
  ADD KEY idx_poll_cursor (track_status, last_polled_at);
