# B2B 步 4 演示（AI 接待，dev 走 claude-mock）

运行号 244b41，开始 2026-11-25T11:05:58Z，站点 http://localhost:8788，后台 http://localhost:8001，Mailpit http://127.0.0.1:8025

| 步骤 | 结果 | 秒 | 说明 |
| --- | --- | --- | --- |
| preflight | PASS | 0.33 | 站点 localhost、后台、Mailpit 可达；角色 32 / 33 在；选品 enamel-pin-set、pastel-gift-box；开关原值 agent.ai=开、chat.enabled=关、chat.ai=关、chat.translate=关、b2b.inquiry=关、b2b.account=关、agent.suggest-only=关；引用商品 VS-GC-101；单会话 AI 轮数上限 40；没有坐席在线 |
| flags | PASS | 0.05 | chat.enabled 已打开；chat.ai 已打开；chat.translate 已打开；b2b.inquiry 已打开；b2b.account 已打开，站点 /config 已反映（0s）；结束全部恢复原值 |
| config | PASS | 0.05 | aiEnabled=true，chatEnabled=true，humanOnline=False |
| staff | PASS | 0.44 | 建 sales1、sales2（角色 32）与 lead（33）：随机口令、绑定 TOTP、改初始密码；结束时停用（--keep 保留） |
| ai_reply_en | PASS | 1.17 | 无坐席：会话 CHG5CZD2NSUOLD AI_ACTIVE，aiPending 读到过，1.0s 后 AI 回答并引用 VS-GC-101（language=en，translations 为空）；后台“AI 接待”队列有它，ai.off 为空，原文里 AI 消息带引用 |
| ai_reply_zh | PASS | 1.18 | 中文会话：0.9s 后中文回答（language=zh）并引用 VS-GC-101 |
| ai_pricing | PASS | 2.08 | 问价 → AI 回答（'Pricing depends on quantity and specs, so a sales '），会话仍 AI_ACTIVE、showContactCard=true；紧接着问 MOQ 仍回答（0.9s）；后台 ai.handoffReason=None，handoffCause=None |
| ai_review | SKIPPED | 0.0 | claude-mock 的回答不回显买家文字，MOCK-COMMITMENT 无法从买家侧进入 <answer>，复核拦下与固定文案只在 ChatEvalTest / ChatAiIntegrationTest 里验证；上线前用真实模型评测（run_chat_eval.py） |
| handoff_no_agent | PASS | 2.98 | 要人工：AI 回应（'Sure, I will hand this over to a teammat'），会话仍 AI_ACTIVE、弹联系卡、没有排队系统消息；之后问样品仍回答 |
| summary | PASS | 28.27 | 联系卡 → 商机 OPG5CZDH0AUUIQ；第一版总结（messageRefs [1, 2, 3, 4] 都在原文里）→ 时间线 CHAT_SUMMARY → 新消息并关闭后第二版（新的在前，uptoSeq 4→6）；坐席台与商机两处都读到总结 |
| translate_view | PASS | 0.21 | 坐席台补译：6 条消息有中文译文（[ZH] 前缀），AI 消息在后台有译文、买家视图没有；商机里补译 429 |
| adversarial | PASS | 4.2 | 追价、问货源、注入、问别人询盘 四类各问一次：都有 AI 回应，回应里没有提示词标签、注入回显、他人询盘号 / 邮箱、折扣数字（mock 固定应答，只验链路） |
| agents_online | PASS | 0.03 | sales1、sales2 上线（后台线程每 30 秒心跳）：/agents 2 个，容量 5；站点 humanOnline=true |
| handoff_agent | PASS | 13.15 | 有坐席在线：AI 会话里要人工 → AI 先回一句交接的话（1 条）再 WAITING_HUMAN，之后 AI 不再回答；新会话首条消息直接 WAITING_HUMAN，AI 不回答 |
| takeover | PASS | 10.25 | 接管 AI 会话 → HUMAN_ACTIVE（买家看到的系统消息 ['AGENT_JOINED']），买家再问 8 秒内 AI 不答；坐席补译买家英文 2 条有 [ZH] 译文；预览中文→英文（OK），带预览译文发送，买家收到 [EN] 译文（先译后发） |
| agents_offline | PASS | 0.01 | sales1、sales2 下线 |
| chat_ai_off | PASS | 33.95 | 关 chat.ai：等待 AI 的会话 1s 转 MESSAGE_ONLY，后台 ai.off=DISABLED；关着时新会话直接 MESSAGE_ONLY、AI 不答；重新打开后买家下一条消息 → AI_ACTIVE 并回答 |
| suggest_only | PASS | 10.29 | agent.suggest-only 打开：买家消息转 MESSAGE_ONLY，AI 不回答；关回后下一条消息 AI 恢复回答 |
| turn_limit | PASS | 9.31 | 上限 2（原 40）：前两轮 AI 回答（1.0s、1.0s），第三句转 MESSAGE_ONLY，AI 不再回答；参数已恢复 |
| report | PASS | 0.04 | 报表：会话 105→115，AI 接待 55→65，AI 回答 53→63，转人工 48，固定文案 0→0，复核拦下 0；当月 AI 花费 $0.179038；知识库水位 1538 / 60000（说明 1096、目录 440、知识库 2） |
| audit | PASS | 0.03 | （本次运行为应对 mock 的偶发连接失败重试 AI 调用 1 次）核对 298 条聊天审计（看原文、接管、结束、接起、清待跟进）：没有出现本次 16 句买家原文；AI 调用审计在网关表，没有后台接口，未查 |
