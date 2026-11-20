-- 归属：agent（agt_prompt）。平台 SPI 计划 X4（设计变更 platform-spi #660–#679）：上架后复盘的 AI 建议提示词登记（正文在
-- modules/selection/src/main/resources/prompts/selection-review/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
-- 动作网关（N2）的 listing.delist、listing.retitle 策略（L1，retitle perProductPerWeek 1）待 N2 合并后补登记（agt_action_policy 由 N2 新增）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (6000008, 'selection-review', 1, '1fc72875b0c7b03d40bc6acb2f2a006ed09bb4f2806332d50bca3d50fb7a53fc', '选品员：上架后复盘（实际对比预期，五类建议之一：加推 / 维持 / 调整 / 观察 / 建议下架；只是建议，下架条件由代码护栏把关）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
