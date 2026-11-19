-- 归属：agent（agt_prompt）。平台 SPI 计划 X1（设计变更 platform-spi #611）：选品网页搜索来源的两个提示词版本登记（正文在
-- modules/selection/src/main/resources/prompts/<code>/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (6000001, 'trend-discover', 1, 'c0ba3b0638ad86f09d2ebad324b146db61e49c6f96e7e1383e5ba9eed4dbfa23', '选品员：网页搜索发现热点（礼品指南、榜单），结构化输出主题与证据', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (6000002, 'trend-verify', 1, 'fa9e55686bcc47cf97fb72dba800ab3875a3a3ee605101c1c854f1e4ce44b9b8', '选品员：网页搜索验证关键词被提及次数与证据', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
