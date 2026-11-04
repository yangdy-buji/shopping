-- 归属：config（sys_config、feature_flag）。切片 U2 搜索运营（变更 iteration-5 #220–#239）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('search.hot-terms.min-count', '20', 'INT', '热搜词：近 7 天搜索次数下限（低于此值不进入 STAT 热搜）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('search.hot-terms.stat-limit', '20', 'INT', '热搜词：统计合成的词数上限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('search.query-stat.retention-days', '400', 'INT', '查询统计保留天数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
  ('search.force-degraded', 0, NULL, '强制搜索走 MySQL 降级（OpenSearch 维护、故障演练）；开启后联想返回空，搜索提示结果可能不完整', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
