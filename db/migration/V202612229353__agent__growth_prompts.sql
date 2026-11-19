-- 归属：agent（agt_prompt）。平台 SPI 计划 G2（设计变更 platform-spi #710–#729）：帖子创意提示词版本登记（正文在
-- modules/growth/src/main/resources/prompts/growth-creative/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
-- 动作网关（N2）的 post.publish 策略（L1）待 N2 合并后补登记（agt_action_policy 由 N2 新增）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (7000001, 'growth-creative', 1, '10c1c71a712c81a4dd5ccc17bb83d47ea3cf06bf01590569de42d5da0746d82b', '营销员：帖子创意与各平台变体（Sonnet，结构化输出；红线写进系统提示，输出后再过内容检查）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
