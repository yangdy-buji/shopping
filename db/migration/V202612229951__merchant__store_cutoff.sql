-- 归属：merchant（store）。每日截单与次日可取时间（用户 2026-12-28 决定：23:00 截单，次日 13:00 后可取；变更 cn-#144，设计 24 页 §5.2）。
ALTER TABLE store
  ADD COLUMN pickup_cutoff_time TIME NULL COMMENT '每日截单时间；与 pickup_ready_time 一起设置时次日到货，否则按备货时长',
  ADD COLUMN pickup_ready_time  TIME NULL COMMENT '到货日几点后可取';
