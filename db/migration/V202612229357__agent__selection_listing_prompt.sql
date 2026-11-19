-- 归属：agent（agt_prompt）。平台 SPI 计划 X3（设计变更 platform-spi #640–#659）：一键上架的上架文案草稿提示词登记（正文在
-- modules/selection/src/main/resources/prompts/selection-listing-draft/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (6000007, 'selection-listing-draft', 1, 'd6258c6cec2d1ec2ab62f787e01fb74084688d5548065408b78bd0d5d96416c7', '选品员：一键上架的上架文案草稿（标题、卖点、描述、类目属性；系统提示含内容红线，输出后再过 ContentGuardApi）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
