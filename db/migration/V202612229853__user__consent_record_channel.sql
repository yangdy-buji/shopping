-- 归属：user。注册同意的渠道（中国站变更 cn-#63）：中国站注册须勾选“同意用户协议与隐私政策、确认已年满十四周岁”，同意证据记下发生的端
-- （web / h5 / miniprogram / app）；旧记录与非注册来源为空。只加可空列，前向兼容。
ALTER TABLE consent_record
  ADD COLUMN channel VARCHAR(16) NULL COMMENT '同意发生的端：web / h5 / miniprogram / app（cn-#63）' AFTER user_agent;
