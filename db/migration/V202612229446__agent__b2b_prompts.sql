-- 归属：agent（agt_prompt）。B2B 步 1 T8：商品文案 AI 翻译草稿的提示词版本登记（正文在
-- modules/b2b/src/main/resources/prompts/b2b-listing-translate/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (7000002, 'b2b-listing-translate', 1, '8e04e4592d87c45a04345c08eb4d5b459f7a30112716fa4385fb5fc7c7c87c3a', 'B2B 编辑：商品展示文案中英互译草稿（LIGHT，结构化输出；只回草稿，由人确认后保存）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
