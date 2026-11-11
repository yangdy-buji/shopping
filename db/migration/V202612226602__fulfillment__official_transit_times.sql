-- 归属：fulfillment。送达时效按官网口径（用户 2026-11-10 决定，docs/design-changes/iteration-5.md #663、#678）：
-- 订单 1–3 个工作日内发出；Standard 3–7 个工作日、Expedited 2–3 个工作日送达。
--
-- 预计送达 = 发货日（仓库截单 + 备货天数 handling_days，按工作日，DeliveryCalendar）+ 时效表 min / max 工作日。
-- 本迁移只改时效表（全美各分区统一，zone 9 是属地与未知分区的兜底，AK / HI / PR 也落在这里）；
-- 备货天数在仓库上（inventory，默认 1 天，截单 14:00），不改：截单前下单第 1 个工作日发出、截单后第 2 个，
-- Standard 送达为下单后 4–8 / 5–9 个工作日，落在官网“1–3 天发出 + 3–7 天运输”的 4–10 天之内，最早日期等于官网下限。
--
-- 前向兼容、只改未被覆盖的数据：只改 source = 'PUBLISHED' 且 min / max 仍等于原种子值（V202611191802）的行；
-- 历史统计（source = HISTORY）与运营改过的行不动。

UPDATE transit_time SET min_days = 3, max_days = 7, updated_at = UTC_TIMESTAMP(3)
 WHERE service_level = 'STANDARD' AND source = 'PUBLISHED'
   AND ((zone IN (1, 2) AND min_days = 2 AND max_days = 3)
     OR (zone = 3 AND min_days = 2 AND max_days = 4)
     OR (zone = 4 AND min_days = 3 AND max_days = 4)
     OR (zone = 5 AND min_days = 3 AND max_days = 5)
     OR (zone IN (6, 7) AND min_days = 4 AND max_days = 5)
     OR (zone = 8 AND min_days = 4 AND max_days = 6)
     OR (zone = 9 AND min_days = 5 AND max_days = 8));

UPDATE transit_time SET min_days = 2, max_days = 3, updated_at = UTC_TIMESTAMP(3)
 WHERE service_level = 'EXPEDITED' AND source = 'PUBLISHED'
   AND ((zone IN (1, 2, 3, 4) AND min_days = 1 AND max_days = 2)
     OR (zone IN (5, 6, 7, 8) AND min_days = 2 AND max_days = 3)
     OR (zone = 9 AND min_days = 2 AND max_days = 4));
