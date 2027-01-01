-- 归属：merchant（store）。门店同城即时配送设置（变更 cn-#170，设计 24 页 §6）：商家按门店决定开不开、送多远、收多少。
ALTER TABLE store
  ADD COLUMN instant_enabled  TINYINT(1) NOT NULL DEFAULT 0 COMMENT '开通同城即时配送',
  ADD COLUMN instant_settings JSON       NULL COMMENT '按距离分档的配送费、起送价、备货时长：{"currency","tiers":[{"maxMeters","fee"}],"minAmount","prepMinutes"}';
