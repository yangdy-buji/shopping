-- 归属：agent（agt_prompt）。平台 SPI 计划 N3（设计变更 platform-spi #550–#569）：经营日报解读提示词版本登记（正文在
-- modules/agent/src/main/resources/prompts/daily-digest/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (5500001, 'daily-digest', 1, '5bdb144fe7d1f57343df71d59bb40fb7ef8fcf3078ed38986ff694d69bffd344', '财务助理：经营日报解读（只用输入数字，结构化输出 highlights / risks；数字对不上即作废）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
