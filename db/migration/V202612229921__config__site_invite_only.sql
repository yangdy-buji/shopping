-- 归属：config。邀约内测（中国站变更 cn-#108）：打开后所有人能浏览，只有名单里的手机号能注册和下单；缺省关闭，美国站不受影响。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.invite-only.enabled', 'false', 'BOOL', '邀约内测：true = 只有受邀手机号能注册和下单，其他人只能浏览；已有账号照常登录', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.invite-only.phones', '', 'STRING', '邀约内测的受邀手机号，多个用逗号分隔（改了即时生效）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.invite-only.notice', '', 'STRING', '邀约内测打开时的全站顶部公告（代替首页配置里的顶部公告，最多 200 字；空 = 不代替）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
