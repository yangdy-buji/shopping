-- 归属：agent（agt_prompt）。平台 SPI 计划 X2（设计变更 platform-spi #624–#628）：选品流水线四个提示词版本登记（正文在
-- modules/selection/src/main/resources/prompts/<code>/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (6000003, 'selection-cluster', 1, '24ddc5e07bb59ce773d8ca76925eb90b897ef805816d5b1d58a7ebcaad226cc7', '选品员：信号归一聚类成趋势主题、映射平台类目、生成搜索词（Haiku，批量）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (6000004, 'selection-rerank', 1, 'b8d2e70094932bc8ae9ba1aa15cca70cb14e68f962ff55fc0f4515288e02ce8b', '选品员：货源目录结果按主题样例描述重排（Haiku）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (6000005, 'selection-brand-screen', 1, 'e83779c303965af251a94c6214c3d19b0b226a1a7e571f3084aff09f63cbf537', '选品员：标题第三方品牌 / 知名 IP 初筛，宁严勿松（Haiku）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (6000006, 'selection-analysis', 1, '6ddcf969f034851e2581a1ae720e72379e47a6e51fffc0e5a97ce9d6dfcfa625', '选品员：单品分析报告（Sonnet + 网页搜索，结构化输出 ProductAnalysis）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
