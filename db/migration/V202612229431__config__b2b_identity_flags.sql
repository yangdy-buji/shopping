-- 归属：config。B2B 贸易站步 1（设计 22-B2B 贸易站 §4.1）：业务身份 2b / voyageseek.2b / self.voyageseek.2b、站点发布开关（默认关）、
-- 发布去抖与超时参数、展示内容违禁词初稿（换行分隔，运营可改）、标签 plat.b2b（打在商品上，标记「进 B2B 站」，买家不可见）。
INSERT INTO biz_identity (code, name, parent_code, status, created_at, updated_at) VALUES
  ('2b',                 '面向企业（B2B 贸易站）', NULL,            'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('voyageseek.2b',      '站点 VoyageSeek',        '2b',            'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('self.voyageseek.2b', '自营',                   'voyageseek.2b', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('b2b.site-publish', 0, NULL, 'B2B 站点快照发布：关闭时后台不能发布与回滚，自动发布也不运行', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('b2b.publish.debounce-seconds', '300', 'INT', 'B2B 内容变更后自动发布的去抖时间（秒）：最后一次变更起这么久没有新变更才发布', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.publish.live-timeout-seconds', '900', 'INT', 'B2B 发布从构建开始到站点确认上线的最长等待（秒），超时记失败并告警', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.listing.blocked-terms', 'alibaba
1688
aliexpress
taobao
dhgate
made-in-china
supplier
factory price
wholesale price
阿里巴巴
淘宝
供应商
货源
工厂价
出厂价
FDA approved
medical grade
cure
antibacterial 99
100% safe
best in the world
医用级
治愈
最佳
第一
国家级', 'STRING', 'B2B 展示内容违禁词（每行一个，不区分大小写）：命中不能发布（货源平台名、医疗与绝对化宣称等）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO ext_definition (code, owner_type, owner_id, kind, value_type, enum_values, targets, writable_by, buyer_visible, seller_visible, propagate, capabilities, required_on_purchase, max_length, status, version, effective_from, created_by, created_at, updated_at) VALUES
  ('plat.b2b', 'PLATFORM', 0, 'TAG', 'BOOL', NULL, JSON_ARRAY('PRODUCT'), JSON_ARRAY('OPS','SYSTEM'), 0, 1, NULL, NULL, 0, NULL, 'ACTIVE', 1, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
