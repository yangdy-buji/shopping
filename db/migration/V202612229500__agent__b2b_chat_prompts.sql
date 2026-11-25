-- 归属：agent（agt_prompt）。B2B 贸易站步 4（设计 22-B2B 贸易站 §7）：在线聊天的四个提示词版本登记（正文在
-- modules/chat/src/main/resources/prompts/<编码>/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (7000003, 'b2b-chat-reply', 1, '05ca6f2267c4b38551ba267806ea92fbeb38c3dd418836d287704ed45faaf470', 'B2B 在线聊天：AI 接待回答（STANDARD，结构化输出；过 ChatReplyRules 与模型复核才发给买家）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (7000004, 'b2b-chat-summary', 1, '15aa512b3578390ff5be0e784d3da7848dbff826074d0cc22959a6b6302ffc2b', 'B2B 在线聊天：会话总结（STANDARD，中文结构化，只给员工）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (7000005, 'chat-translate', 1, '4b79b4cf6bf8272855f0fc279038a00e8b8288e0e0d5756916edbb4ac460ea36', 'B2B 在线聊天：逐条翻译（LIGHT，带外贸术语表）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (7000006, 'b2b-chat-review', 1, 'e623209df2640fb87e527d174de6752f7a99ae2f679386a3e5155f054e7f3172', 'B2B 在线聊天：回答发出前的复核（LIGHT，结构化布尔；必经，任何异常按没过）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
