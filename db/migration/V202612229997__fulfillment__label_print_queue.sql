-- 归属：fulfillment（package）。面单自动打印队列（用户 2026-12-30，变更 cn-#165）：打印助手领取、打印、回报；人工打印过的不再自动打。
ALTER TABLE `package`
  ADD COLUMN print_claimed_at DATETIME(3) NULL COMMENT '打印助手领取时刻（UTC）：5 分钟没回报可重新领取',
  ADD COLUMN print_attempts INT NOT NULL DEFAULT 0 COMMENT '自动打印领取次数，到上限后只能人工打印',
  ADD COLUMN printed_at DATETIME(3) NULL COMMENT '第一次打印的时刻（UTC），自动或人工；为空表示没打印过';
