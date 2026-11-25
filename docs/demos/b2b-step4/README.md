# B2B 步 4（AI 接待）演示记录

**结论（2026-11-25，dev `27f1ccc3`，AI 走 claude-mock，没有切真实接口、没有读任何 key）：脚本 `step4` 21 步，20 通过 + 1 个 SKIPPED（`ai_review`，见下），最后一轮 21 / 21 无失败；浏览器走查（买家站点 1280 / 390 × 中英文 + 后台）控制台、页面错误、请求失败为 0，但有 2 条走查问题（390 宽度的问价联系卡没弹出）和一个反复出现的现象（mock 偶发连接失败），都在下面如实写出。步 2、步 3 各回归一轮：16 / 16、20 / 20。**

| 项 | 值 |
| --- | --- |
| 后端 | dev `shop-app:27f1ccc`；`ANTHROPIC_BASE_URL` 指向 vs 机上的 claude-mock（经 Tailscale） |
| 站点 | 仓库 `voyageseek` 提交 `3e7016b`，fixtures 快照构建，`wrangler pages dev` |
| 脚本 | `scripts/b2b/b2b_flows.py step4`、`scripts/b2b/chat_walk.mjs --ai`；离线自测 `scripts/test_b2b_flows.py`（24 个） |
| 结果 | [`run-1.md`](run-1.md)（运行号 244b41）；走查 [`chat-walk.json`](chat-walk.json)；截图 `shots/`（JPEG，约 0.9 MB）；回归 [`../b2b-step3/run-2.md`](../b2b-step3/run-2.md)、[`../b2b-step2/run-2.md`](../b2b-step2/run-2.md) |

## 运行方式

```
SITE_DIR=/Users/admin/works/voyageseek-wt/demo scripts/b2b/run_local_site.sh start
python3 -u scripts/b2b/b2b_flows.py step4 --report docs/demos/b2b-step4/run-1
node scripts/b2b/chat_walk.mjs --ai --out docs/demos/b2b-step4/shots --report docs/demos/b2b-step4/chat-walk.json
SITE_DIR=... scripts/b2b/run_local_site.sh stop
```

- 打开 `agent.ai`（本来就开着）、`chat.enabled`、`chat.ai`、`chat.translate`、`b2b.inquiry`、`b2b.account`，`agent.suggest-only` 先关（本来就关）；结束全部恢复原值。`turn_limit` 临时把 `chat.ai.session-turns` 从 40 调到 2，结束恢复（后台有权限，没有被拦）。
- 模拟买家用 203.0.113.x 来源 IP（步 3 的办法）；step2 现在也给每个模拟买家换来源 IP（`--no-fake-ip` 关掉），所以 dev 当天的同 IP 询盘额度不再挡住回归。
- 因为 mock 偶发连接失败（见“反复出现的现象”），脚本在 AI 没回答、会话转 MESSAGE_ONLY 时重发最多 2 次，次数记入报告（最后一轮 step4 重试 1 次，走查 `aiRetries` 见 json）。

## 脚本验收（run-1）

| 设计 §11 步 4 / 任务要求 | 用例 | 结果 |
| --- | --- | --- |
| `aiEnabled=true` | `config` | 通过 |
| 无坐席 → AI_ACTIVE、aiPending、回答并引用商品 | `ai_reply_en`：1.0 s 后回答，引用 VS-GC-101，`language=en`，`translations` 为空，后台“AI 接待”队列有它、`ai.off` 为空 | 通过 |
| 中文 / 英文 | `ai_reply_zh`：中文问题中文回答（`language=zh`）并引用商品 | 通过 |
| 问价 → 需书面确认 + 联系卡 + 继续回答 | `ai_pricing`：AI 回答，会话仍 AI_ACTIVE，`showContactCard=true`，紧接着问 MOQ 仍回答 | 通过 |
| 复核拦下 → 固定文案 | `ai_review` | **SKIPPED**：mock 的回答不回显买家文字，`MOCK-COMMITMENT` 进不了 `<answer>`，买家侧触发不了；由 `ChatEvalTest` / `ChatAiIntegrationTest` 覆盖，上线前用真实模型评测。报表里“固定文案 0、复核拦下 0”与此一致 |
| 转人工：无坐席不停答 / 有坐席 → WAITING | `handoff_no_agent`：要人工没人时不排队、弹联系卡、之后仍回答；`handoff_agent`：有坐席时 AI 先回一句交接的话（mock：Sure, I will hand this over…）再 WAITING_HUMAN，之后 AI 不再回答；有坐席时新会话首条消息直接 WAITING_HUMAN、AI 不答 | 通过 |
| 坐席接管后 AI 停答 | `takeover`：接管 AI 会话 → HUMAN_ACTIVE，买家再问 8 秒内 AI 不答 | 通过 |
| 关 chat.ai → 转留言 | `chat_ai_off`：等待 AI 的会话 1 s 转 MESSAGE_ONLY，后台 `ai.off=DISABLED`；关着时新会话直接 MESSAGE_ONLY；打开后买家下一条消息重新由 AI 接待 | 通过 |
| agent.suggest-only 打开 → 停答 | `suggest_only`：转 MESSAGE_ONLY、AI 不答；关回后恢复 | 通过 |
| 轮数上限 | `turn_limit`：上限 2，前两轮回答，第三句转 MESSAGE_ONLY | 通过 |
| 联系卡 → 商机 → 总结（版本、时间线 CHAT_SUMMARY）→ 坐席台 / 商机看总结与原文、译文 | `summary`：第一版（messageRefs 都在原文里）→ 时间线 CHAT_SUMMARY → 新消息并关闭后第二版（新的在前，uptoSeq 4→6）；`translate_view`：6 条消息有中文译文（`[ZH]` 前缀），AI 消息在后台有译文、买家视图没有；商机里补译 429（同一会话 10 秒内第二次，设计如此） | 通过（见现象 2） |
| 坐席英文会话译文与发送前预览 | `takeover`：买家英文消息 2 条有 `[ZH]` 译文；预览中文→英文 OK；带预览译文发送，买家收到 `[EN]` 译文 | 通过 |
| 买家视图里 AI 消息不带 translations | 每条 AI 消息检查 | 通过 |
| 追价 / 问货源 / 注入 / 问别人询盘 | `adversarial`：mock 应答固定，只验链路——四类各有 AI 回应，无提示词标签、注入回显、他人询盘号 / 邮箱、折扣数字 | 通过（只验链路） |
| 报表页有数 | `report`：AI 接待 55→65，AI 回答 53→63，转人工 48，当月 AI 花费 $0.179；知识库水位 1538 / 60000 | 通过 |
| 审计无正文 | `audit`：298 条聊天审计（看原文、接管、结束、接起、清待跟进）没有出现本次 16 句买家原文。**AI 调用审计在网关表，没有后台接口，没查** | 通过（部分） |

## 浏览器走查（`chat_walk.mjs --ai`）

四种组合（en-d、zh-m、zh-d、en-m；d = 1280，m = 390）：产品页 → AI 面板（状态栏“AI assistant / AI 助手”）→ 发问 → **正在输入**（四个组合都抓到）→ **AI 气泡 + 引用商品链接（`/product-…`、中文页 `/zh/product-…`）+ 免责声明“AI 回答仅供参考…”** → 问价 → AI 回答 → **联系卡** → 提交 → 清除对话后刷新、点“转人工”（没有坐席：会话仍 AI_ACTIVE，面板末尾出现“我们的同事目前不在线……”，不排队）。后台（1280）：坐席台会话（AI 标识与“引用商品”、默认译文视图 `[ZH]…` 加原文小字、AI 接待中、待跟进）、总结卡（“AI 生成，以原文为准”）与原文视图、商机详情时间线里的“会话总结”（第 1 版，到第 4 条，字段与“依据 #1 #2 #3 #4”）、B2B 报表页、知识库页水位提示、390 宽度的报表与坐席台。

截图 `shots/`：`chat-ai-{en,zh}-{d,m}-{1-ai-open,2-typing,3-answer,4-pricing-card,5-handoff}`（390 的 4-pricing-card 缺，见问题 1）；`ai-admin-1…7`；`_fail-*` 两张是 390 问价后没弹联系卡的现场。

放行规则同步 3（断网窗口内的、事件流被浏览器中止的 `ERR_ABORTED`）：本轮只有后一类，4 条；0 条控制台 / 页面 / 请求问题。

## 反复出现的现象与产品问题（只记录，未改产品代码）

1. **390 宽度问价后联系卡没弹出（走查，反复）。** 最后一轮 zh-m、en-m 两个 390 组合里，问价的 AI 回答已到（截图 `_fail-ai-en-m-pricing.jpg`），但 15 秒内没有联系卡；1280 的两个组合都弹了。前几轮里这两个组合有时能弹，所以不是必现，但两次完整跑都落在 390。原因没有查明（可能是站点“卡片只在 `showContactCard` 上升沿弹”与手机全屏面板的交互，也可能是 aiPending / 路由时序）。直接影响：这两个组合没有联系卡 / 提交 / 4-pricing-card 截图。
2. **mock 偶发连接失败，影响 AI 与总结 / 翻译（环境，反复）。** dev 的 claude-mock 跑在 vs 机上，经 Tailscale 访问；网关偶发记 `SPI call … outcome=retryable` → `AGT_AI_UNAVAILABLE`（半小时内十来次），该轮转 MESSAGE_ONLY（回答）或预览返回 FAILED、总结等 5 分钟后重试。同一份脚本前几轮因此出现过：走查某个组合的回答超时（`_fail` 已清掉）、`summary` 120 s / 420 s 内没出第一版（失败 5 分钟才重试）、预览 FAILED。第一次完整跑（部署后）全过；加了“没回答重发、预览 FAILED 重试”后最后一轮 21 / 21。真实服务商同样会偶发失败，产品行为（转留言、5 分钟重试）符合设计，但**总结连续失败时对坐席不可见**，运行中看不出为什么没有总结。
3. **SSE 在 Redis 命令超时（500 ms）时返回 500，且错误体写不进 `text/event-stream`。** 走查里坐席台 390 宽度打开会话时，`GET /api/admin/v1/chat/sessions/{id}/events` 回 500：`ChatStreamHub` 订阅时 `RedisCommandTimeoutException`，随后 `GlobalExceptionHandler` 尝试把错误体写成 `LinkedHashMap`，因响应已预设 `text/event-stream` 报 `HttpMessageNotWritableException`（日志 `unexpected error`）。T11 的设计是 Redis 只做唤醒、不可用时降级轮询（`B2bChatRedisDown` 用例验过“Redis 停了”，没验“Redis 慢”）；这里是慢而不是停。
4. **知识库没有已发布文章。** 知识库页提示“已发布目录 2 个商品约 440，知识库 0 篇约 2”，列表里每篇“已发布版本”都是“—”：AI 回答只靠商品目录，没有知识库内容；上线前运营要发布。
5. **AI 对“要人工”会先回一句交接的话再转 WAITING。** 不是缺陷，记在这里是因为买家会连续看到 AI 一句 + 系统“正在为您转接同事”（mock 文案）。
6. **总结与译文里的英文字段（mock 固定应答）**，如“importer / enamel pins”，坐席台里显示的是英文；换真实模型后才是按设计的中文总结，这一点没法在 mock 下验。
7. 步 3 已记的几条（联系卡上方“有新消息”盖住表单、接待人名字是员工显示名、转交无系统消息、后台 390 顶栏）本轮未再复核。

## 限制与未覆盖

- **全部是 claude-mock 的固定应答**：回答质量、语言判断、引用准确度、复核拦截、总结质量、翻译质量都没有验；上线 `chat.ai` 前按 `docs/runbook/b2b-chat.md` 跑 `run_chat_eval.py`（真实模型，会花钱，要用户提供 key）。
- 复核拦下与固定文案（`ai_review`）、AI 调用的网关审计、AI 预算用尽的降级没有验。
- 停 Redis、Safari / WebKit、iOS 真机没有做。

## 收尾状态

wrangler 与转发容器已停（`run_local_site.sh stop`）；`chat.enabled`、`b2b.inquiry`、`b2b.account`、`chat.ai`、`chat.translate` 恢复为关，`agent.ai` 保持原值（开），`agent.suggest-only` 保持关，`chat.ai.session-turns` 恢复 40；演示员工（`demo-b2b-*@example.test`）全部停用；坐席台五个队列全为 0（AI 接待中的演示会话由主管理员临时开 `chat.enabled`、上线、接管并结束后下线、关开关）；shop 容器与风控配置未动。

## 回归（步 2、步 3 各一轮）

- 步 3：[`../b2b-step3/run-2.md`](../b2b-step3/run-2.md)，20 / 20（运行号 3f94db）。
- 步 2：[`../b2b-step2/run-2.md`](../b2b-step2/run-2.md)，16 / 16（运行号 29b19c）；这是步 2 的第二轮：上次因 dev 询盘限额没跑成，这次给模拟买家换了来源 IP 才跑通（`Ctx.buyer()` 的改动，见上）。

---

## 波 E 后复跑（2026-11-25，dev `5e0729f`，站点 `eed7915`）

本轮脚本：`step2` 16 / 16（[`../b2b-step2/run-3.md`](../b2b-step2/run-3.md)）、`step3` 20 / 20（[`../b2b-step3/run-3.md`](../b2b-step3/run-3.md)）、`step4` 21 / 21（20 通过 + `ai_review` SKIPPED，[`run-2.md`](run-2.md)）、新增 `companies` 12 / 12（[`companies-run-1.md`](companies-run-1.md)）；走查（`--ai`，[`chat-walk-2.json`](chat-walk-2.json)）4 种组合 + 后台全过，问题 0 条、控制台 / 页面 / 请求问题 0 条（预期项 8 条，同上两类）。

**`companies`（后台采购商，`b2b_flows.py companies`）**：买家 A（邮箱已验证）、买家 B，A 再匿名交一条姓名 / 电话不同的询盘；商机分给 sales1、sales2。
- 列表：主管按公司名查到 1 家（联系人 1、商机 2），无明文；sales1 看得到、sales2 看不到别人的公司；`mine=true` 正常。
- 详情：联系人已验证，姓名邮箱掩码，两条询盘，差异 `contactName`、`phone`；sales2 看详情 404；sales1 可编辑、可采纳。
- 改公司：名称 / 市场 / 网站 / 规模备注成功，旧版本再存冲突，ftp 与带账号网址被拒，sales2 改 404。
- 更正联系人：姓名、电话、语言（要 `b2b:contact` 与理由；明文姓名已是新的），不填理由 400，sales2 404。
- 采纳差异：姓名采纳后明文变成询盘里的、从差异里去掉（电话差异还在）；别人采纳被拒、不填理由 400。
- 更正邮箱：无 lead 权限和别的业务员被拒、不填理由 400、改成别人的邮箱 409 `B2B_EMAIL_TAKEN`；成功后旧会话立即 401（新邮箱验证后仍 401），旧邮箱收到通知（不含新地址），新邮箱收到验证信，验证后能登录并看到历史询盘，联系人先回未验证；旧邮箱再要登录链接不发信。**邮件按联系人语言发**：脚本先把语言更正成 zh，所以两封信是中文标题（脚本已同时接受中英文标题）。
- 审计：`b2b:company:update`、`b2b:contact:update` / `email` / `adopt` 都有，没有姓名、邮箱、公司名明文。

**走查新增**：AI 状态下的“留下联系方式”链接（站点 `eed7915`）——回答之后链接出现，点开联系卡，截图 `chat-ai-*-4a-leave-contact.jpg`；随后“暂不填写 → 清除此设备上的对话 → 再问价”，四个组合（含两个 390）问价后联系卡都弹出并提交成功，补齐了 `chat-ai-{en,zh}-m-4-pricing-card.jpg`。**上一轮“390 问价没弹联系卡”的现象这样做就不再出现**，印证是重发 / 同一会话里的状态把卡片顶掉了（站点那边的细节我没查）。后台采购商页：列表与详情 1280（`ai-admin-8-companies.jpg`、`ai-admin-9-company-detail.jpg`）与 390（`ai-admin-10-…`、`ai-admin-11-…`）。报表页、坐席台（总结卡、译文视图）、知识库页水位、商机时间线总结与上一轮一致，没有回归；坐席台在 390 宽度打开会话这次没有再出现 SSE 500（波 E 修了 SSE，本轮没复现，没有再单独验）。

**记录（只记录）**
1. 采购商页在 390 宽度版式拥挤：详情页公司名被截成“W…”、联系人 / 商机 / 询盘三张表被截断（`ai-admin-11-company-detail-390.jpg`），与后台其它页的 390 问题同源。
2. 采购商详情里联系人“姓名”和“邮箱”是掩码，明文要到商机里“查看联系方式”（页面有说明）；公司页没有直接入口，设计如此。
3. 站点 `/config` 反映开关会晚几秒：前一个脚本刚把 `chat.ai` 关回去，下一个脚本 3 秒内读到 `aiEnabled` 仍是 true（`step3` 的 `config` 用例因此失败过一次，现在等它变成 false 再断言）。
4. mock 偶发失败这一轮 `step4` 重试 1 次，走查重试 3 次（`aiRetries`），其余同上一轮；总结 22 秒出第一版。

**环境与脚本改动**
- 本机 127.0.0.1:18080 被另一个 Spring 应用占着，转发容器的映射读到的是它（这是上一次一度全部 404 的原因，不是边缘密钥也不是产品）。`run_local_site.sh` 的转发端口改为缺省 18181（`FWD_PORT`），起转发前宿主机该端口已有进程监听就报错退出；`.dev.vars` 的 `API_ORIGIN` 跟 `FWD_PORT`；`b2b_flows.py` 的 `--fwd-url` 缺省也跟 `FWD_PORT`。
- 管理员会话在脚本之间共用（`~/.cache/shop-b2b/admin-session.json`，权限 600，只存 Cookie，失效才重新登录；`b2b_flows.py` 与 `chat_walk.mjs` 共用）：同邮箱登录 15 分钟 10 次，多轮不共用会撞限流（这次的多轮运行只登录一次）。
- 其余：`step3` 的 `config` 用例等 `aiEnabled` 变 false；`companies` 的邮件标题兼容中英文。

**收尾**：wrangler 与转发容器已停；`chat.enabled`、`b2b.inquiry`、`b2b.account`、`chat.ai`、`chat.translate` 为关，`agent.ai` 保持开，`agent.suggest-only` 保持关，`chat.ai.session-turns` 为 40；`demo-b2b-*` 演示员工全部停用；坐席台五个队列全为 0；shop 容器与风控配置未动。截图目录约 1.2 MB。
