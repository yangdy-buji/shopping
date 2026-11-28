-- 归属：agent（agt_prompt）。变更 5-#795（用户 2026-11-28 决定）：B2B 在线聊天 AI 接待回答提示词 v2，在 v1 基础上要求中文回答使用中文全角标点
-- （，。？！：；等），其余不变。正文在 modules/chat/src/main/resources/prompts/b2b-chat-reply/v2.md（网关按 classpath 读取并核对 SHA-256）。
-- v1 保持 ACTIVE：滚动发布期间旧实例仍按 v1 调用。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (7000007, 'b2b-chat-reply', 2, '3e1e012bd13d8518282011c5e24133dfbefa812c281ed9d58674d943df779fb7', 'B2B 在线聊天：AI 接待回答 v2（中文回答用全角标点；STANDARD，结构化输出；过 ChatReplyRules 与模型复核才发给买家）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
