-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 AI1 第一批（设计变更 platform-spi #560–#579）：事件触发器开关，均默认关闭。
--   agent.triggers：全部 AI 事件触发器的总开关（关闭时触发器什么都不做，不调 AI）；
--   agent.trigger.<技能>：逐个技能（另需 agent.triggers、agent.ai、agent.gateway）。
--   sys_config agent.review-reply.max-rating：评价回复只起草星级不高于它的评价（缺省 3，优先回复差评与中评）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.triggers', 0, NULL, 'AI 事件触发器总开关（新工单、新评价、待审评价扫描）：关闭时不调 AI、不提交动作', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.cs-classify', 0, NULL, 'AI 工单分类与摘要（cs.classify，内部备注）：关闭时不分类，也不起草回复', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.cs-reply-order-status', 0, NULL, 'AI 起草订单状态类回复（cs.reply.order-status，进待我处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.cs-reply-general', 0, NULL, 'AI 起草其他工单回复（cs.reply.general，进待我处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.review-moderate', 0, NULL, 'AI 评价审核建议（只建议通过，review.moderate，进待我处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.review-reply', 0, NULL, 'AI 起草评价回复（review.reply，进待我处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('agent.review-reply.max-rating', '3', 'INT', 'AI 评价回复：只起草星级不高于此值的评价（1–5）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
