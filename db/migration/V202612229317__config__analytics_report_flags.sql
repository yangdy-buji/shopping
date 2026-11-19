-- 归属：config（feature_flag）。平台 SPI 计划 K3（设计变更 platform-spi #420–#439）：支付后自报来源问卷开关，默认关闭；dev / staging 打开验证，上线前打开。
-- 报表与日汇总不设开关（只读自有表；归因关闭时报表为空）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('analytics.survey', 0, NULL, '支付成功页自报来源问卷（可跳过，每个父单只问一次）；关闭时不展示、不接受提交', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
