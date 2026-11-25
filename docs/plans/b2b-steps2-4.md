# B2B 步 2–4：询盘商机、人工聊天、AI 接待 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 采购商在站点询盘、验证邮箱、看询盘与报价、在线聊天；员工在后台跟进商机与接待；无人在线时 AI 接待并给出总结与译文。

**Architecture:** 浏览器只访问站点同源 `/api/b2b/v1/*`，Pages Function 带 `X-Edge-Key` 转发到新接口模块 `web-b2b`；业务在 `b2b`（采购商、询盘、商机、报价）与新模块 `chat`（会话、坐席、AI）。AI 经 agent 网关，无写工具，输出过纯代码检查。

**Tech Stack:** JDK 25、Spring Boot 4、Modulith、`JdbcClient`、MySQL / Flyway、Redis 发布订阅、SseEmitter、PDFBox、React + Ant Design、Astro、Cloudflare Pages Functions。

**状态（2026-11-25）：** 步 2（T1–T10）、步 3（T11–T13）、步 4（T14–T17）代码已合并（PR #182、#184、#185、#186、#187），dev 演示与真实模型评测都通过（`docs/demos/b2b-step2|3|4/`）；`chat.ai` 保持关，等用户确认 b2b-#35。终审与待办见 `docs/handoff.md` B2B 节与 `docs/runbook/b2b-api.md`。迁移号已到 `V202612229509`，后续新迁移须大于它。

**Spec:** `docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §5–§11

## Global Constraints

- 步 1 的约束全部沿用（`docs/plans/b2b-step1-catalog-publish.md` Global Constraints）：业务身份 `self.voyageseek.2b`、表登记 `db/table-owners.yml`、乐观锁条件更新、错误走枚举 + 中英文资源 key、后台写接口 `AdminIdempotency` + 审计、一个迁移文件只归一个 owner、改接口后重生成 openapi 与类型。
- 迁移号：步 2 `V202612229460`–`479`，步 3 `480`–`499`，步 4 `500`–`519`；各任务用自己小节写明的号段，不抢别人的。
- 依赖方向：`web-b2b → b2b、chat、config、user`；`b2b → chat、product、agent、notification、user、config、channel-open`；`chat → agent、notification、user、config`。`chat` 不依赖 `b2b`，也不依赖 channel-open（建会话的人机验证由 web-b2b 先调 `b2b.api.B2bGuardApi`）。
- 联系方式、留言、聊天原文与译文一律 `SecretCipher` 密文落 `VARBINARY/MEDIUMBLOB`；日志、事件、审计 detail、指标不出现明文。
- 价格、供应商、库存、货源不出现在买家接口、AI 输入。报价是例外：只对已验证的本人可见。
- 不向未登录者透露邮箱是否已注册；越权一律 404。
- 开关默认全关：`b2b.inquiry`、`b2b.account`、`chat.enabled`、`chat.ai`、`chat.translate`。
- AI、发信、对象存储、Turnstile 等外部 IO 不在数据库事务里。
- 对外不承诺时效；没有拿到询盘号不显示成功；没有真实在线坐席不显示在线。
- 员工可见范围：有 `b2b:opportunity` 看自己负责的与未分派的；有 `b2b:opportunity-lead` 看全部。
- 现有测试断言只允许两类改动：清单型登记（加一项）、以及本计划点名的设计已批准的行为变化；每处写进任务报告，别的断言不改。
- 站点仓库只在 `b2b` 分支；不推 `master`。不改 Cloudflare 配置。不动 vs。
- 提交信息 Conventional Commits，结尾 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`，邮箱 founder@voyageseekllc.com。

## Review Focus

1. 邮件扫描器预取链接、链接重复点、过期、换浏览器打开 → GET 不消费；第二次给“已失效，重新获取”。落 T6、T9。
2. 双击提交、断网后重试、后端 5xx → 只建一条询盘；表单内容保留；可改走邮件。落 T6、T9。
3. 同一邮箱被第三方拿来提交询盘 → 不覆盖已验证资料、不泄漏历史、确认邮件只发到该邮箱。落 T5。
4. SSE 断线、多标签页、服务重启、Redis 不可用 → 按 seq 补齐，不丢不重。落 T11。
5. 买家在 AI 回答途中又发消息、坐席同时接管、会话被关闭 → 旧回答作废不发出，不双答。落 T14。

## 任务依赖

```text
波 A（共用代码，12/11 前）  T1 接口底座  T2 发信  T3 AI 网关  T4 网关与部署脚本   ← 互不依赖，各自工作区
波 B（步 2）                T5 采购商与询盘 → T6 买家接口 → T7 商机与报价 → T8 后台页面；T9 站点（依赖 T6 契约）→ T10 演示
波 C（步 3）                T11 聊天领域与接口 → T12 坐席台 ；T13 站点聊天组件
波 D（步 4）                T14 AI 接待与总结翻译 → T15 后台与评测、指标 → T16 站点 AI 状态 → T17 全链路演示与收尾
```

每波一个 PR（平台），站点每任务一组提交。

---

### Task 1: 接口底座（web-b2b、会话、CSRF、语言、边缘密钥、chat 骨架）

**Files:** Create `web/web-b2b/**`（pom、package-info、CLAUDE.md、`B2bConfigController`、`B2bIdempotency`、`B2bRateLimiter`、`EdgeKeyFilter`、`EdgeClient`）、`modules/chat/**`（pom、package-info、CLAUDE.md、`api/ChatError`）、`common/.../web/auth/B2bContactOnly.java`；Modify `SessionConfiguration`、`SessionPrincipal`、`Auth`、`AccessInterceptor`、`CsrfFilter`、`I18nConfiguration`、`OpenApiConfiguration`、根 pom、`app/pom.xml`、`application.yml`、`compose.yaml`、`modules/user` 的 `RiskScene` / `VelocityRules` / `Permissions` / `PresetRoles`、`RiskPage.tsx`、ci.yml 的 oasdiff、`generate.mjs`（`contractOnly` 加 `b2b`）、`i18n` 资源；迁移 `…460__config__b2b_step2_flags.sql`、`…461__user__b2b_step2_roles.sql`。
**Test（清单型改动）：** `ModularityTest` 加 `web-b2b`、`chat`；`ArchitectureRules.MODULE_PACKAGES` 加 `chat`；`AppIntegrationTest` 两处数组加 `b2b`；`SessionConfigurationTest`、`CsrfFilterTest`、`AccessPathBypassTest`、`AdminAwareLocaleResolverTest`（构造签名）补用例。

**Produces:**
- Cookie `SHOP_B2B_SID`（路径前缀 `/api/b2b/`，走 `RequestPaths`）；`SessionPrincipal.B2B_CONTACT="B2B_CONTACT"`、`isB2bContact()`；`Auth.b2bContact(request)`（不是该类型 → `COMMON_UNAUTHENTICATED`）、`Auth.b2bContactOptional(request)`；注解 `@B2bContactOnly`。
- `CsrfFilter` 覆盖 `/api/b2b/`，无豁免（匿名写也要令牌），另校验 `Origin` 在 `shop.b2b.allowed-origins` 内（只对 `/api/b2b/` 的写请求；空列表则跳过 Origin 校验仅限 `SHOP_ENV` 不是 `prod`）。
- `EdgeKeyFilter`（顺序在 TrustedProxyFilter 之后、CsrfFilter 之前，只管 `/api/b2b/**`）：`shop.b2b.edge-keys`（`B2B_EDGE_KEYS`，逗号分隔最多 2 把，≥32 字符；为空 → 一律 503 `B2B_EDGE_UNAVAILABLE`；不匹配 → 404）；常量时间比较；`EdgeClient.ip(request)` 只在密钥正确时取 `X-Edge-Client-IP`（合法 IP 才用，否则 `getRemoteAddr()`）。
- `/api/b2b/**` 按 Accept-Language 出中英文（`shop.i18n.b2b-locales` 缺省 `en-US,zh-CN`）。
- `B2bRateLimiter.check(Scene, ip, subject)`（拷 web-buyer 的做法）、`B2bIdempotency.run(...)`（匿名 caller = `v:` + IP 哈希）。
- `RiskScene.B2B_INQUIRY`，默认：同 IP 10 分钟 5 次、1 天 20 次；同邮箱 1 天 10 次 → CHALLENGE / BLOCK 按现有默认规则写法。
- 权限 `b2b:opportunity`、`b2b:opportunity-lead`（敏感）、`b2b:contact`（敏感）、`chat:agent`、`chat:manage`（敏感）；角色 32 追加 opportunity、contact、chat:agent，33 追加全部五个。审计前缀 `chat:` 留存 1 年。
- `GET /api/b2b/v1/config` → `{inquiryEnabled, accountEnabled, chatEnabled, aiEnabled, humanOnline, businessHours?, turnstileSiteKey?, consentVersion, uploadMaxBytes, uploadMaxFiles}`（聊天字段先由开关给 false，T11 接上）；`Cache-Control: no-store`。`consentVersion` 来自 sys_config `b2b.consent-version`（初值 `2026-11`）。
- 开关与 sys_config（迁移 460）：五个开关；`b2b.consent-version`、`b2b.first-follow-hours`=4、`b2b.retention-months`=24、`b2b.upload.max-bytes`=10485760、`b2b.upload.max-files`=5、`chat.retention-days-anonymous`=90、`chat.route.wait-seconds`=60、`chat.route.agent-idle-seconds`=300、`chat.agent.capacity`=5、`chat.ai.session-turns`=40、`chat.ai.visitor-daily`=100、`agent.ai.role-budget.b2b-chat`=50。

- [ ] 测试先写：会话主体隔离（买家 / 员工会话拿 `SHOP_B2B_SID` 路径访问 `@B2bContactOnly` → 401；B2B 会话访问买家与后台 → 401）、路径变体（`/api/b2b;x/`、`/api/%622b/`、`//api/b2b/`）、CSRF 无令牌 403、Origin 不符 403、边缘密钥缺 / 错 / 轮换第二把、伪造 `X-Edge-Client-IP` 无效、语言中英文、OpenAPI `b2b.json` 快照。
- [ ] 实现；`./mvnw -pl app -am test` 相关用例 + `ModularityTest` + `ArchitectureRulesTest` + `AppIntegrationTest` 通过；提交。

### Task 2: 发信改造（语言、回信、按身份选连接）

**Files:** `modules/notification`（`NotificationSendApi`、`NotificationSendService`、`ChannelDeliverer`、`ExternalChannelDeliverer`、`SyncRetryPayloads`）、`channel-messaging`（`OutboundMessage`、`MessagingSpiAdapter`、`MessagingConfiguration`）、`application.yml`、`compose.yaml`；迁移 `…462__notification__b2b_templates.sql`（T5、T7、T11 的模板都在这里建好）。

**Produces:**
- `NotificationSendApi.sendNow(SendNowCommand cmd, SendOptions options)` 与 `sendForEvent` 同形重载；`record SendOptions(String bizCode, String locale, String replyTo)`，`SendOptions.NONE`；**不改 `SendNowCommand`**（70 处调用；记 b2b-#20，偏离设计 §8 的写法、语义相同）。
- `locale` 非空时直接按它选模板（该语言没有 ACTIVE 版本回退 `en-US`），不调 `RecipientResolver`；`recipientType="B2B_CONTACT"` 不按 id 解析任何人。`replyTo` 校验为邮箱且去换行，经 `Reply-To` 头发出。重试载荷带上三个选项（旧载荷无此字段可读）。
- `bizCode` 决定业务身份与连接：缺省仍 `vsmall.2c`；`self.voyageseek.2b` 绑定 provider smtp、连接 `smtp-b2b`（`B2B_MAIL_HOST/PORT/USERNAME/PASSWORD/FROM`，缺省落到 `MAIL_*` 与 `VoyageSeek <no-reply@voyageseekllc.com>`）。
- 模板（`en-US`、`zh-CN` 各一，TRANSACTIONAL）：`B2B_INQUIRY_CONFIRM`（inquiryNo、items、verifyUrl）、`B2B_LOGIN_LINK`（loginUrl）、`B2B_QUOTE_SENT`（quoteNo、accountUrl）、`B2B_CHAT_REPLY_OFFLINE`（accountUrl）；员工（zh-CN 内容放 `en-US` 行，OPS）：`B2B_STAFF_NEW_OPPORTUNITY`、`B2B_STAFF_FOLLOW_DUE`、`B2B_STAFF_MESSAGE_PENDING`。文案不承诺时效。

- [ ] 测试：两个身份同进程发信 From 不同、Reply-To、zh/en 选择与回退、联系人 id 与买家 id 相同不串、重试保留选项、零售发信完全不变（现有测试不改）。
- [ ] 实现并提交。

### Task 3: AI 网关：对话历史与个人信息模式

**Files:** `modules/agent`（`api/AiCallCommand`、`api/AiTurn`、`api/PiiMode`、`application/AiModelGateway`、`domain/PiiGuard`、`domain/ConversationSkill`、CLAUDE.md）、`deploy/docker/claude-mock/{server,test}.mjs`。

**Produces:**
- `record AiTurn(Role role, String text)`，`enum Role {USER, ASSISTANT}`；`AiCallCommand` 增加 `List<AiTurn> history`（缺省空）、`PiiMode piiMode`（缺省 STRICT）、`Set<String> publicVariables`（缺省空），旧构造器全部保留。
- 历史放在 `{{…}}` 渲染出的末条 user 消息之前；首条必须 USER；历史纳入输入哈希与预算估算；不回放 thinking。
- `enum PiiMode {STRICT, CONVERSATION}`：CONVERSATION 查邮箱、电话、卡号，不查街道与变量名姓名规则；历史文字按同一模式查。`publicVariables` 指定的变量不查。
- `enum ConversationSkill {B2B_CHAT_REPLY("b2b-chat-reply","b2b-chat",STANDARD), B2B_CHAT_SUMMARY("b2b-chat-summary","b2b-chat",STANDARD), CHAT_TRANSLATE("chat-translate","b2b-chat",LIGHT)}`，带 `allowedPublicVariables()`（REPLY：`catalog`、`kb`；其余空）。网关运行时核对：`piiMode != STRICT` 或 `publicVariables` 非空而技能、角色不在名单 → `AGT_PII_MODE_NOT_ALLOWED`。不进 `AgentSkill`（该枚举要求有动作；记 b2b-#21，偏离设计写法、护栏等价）。
- claude-mock：标记 `B2B chat assistant for VoyageSeek` → 合法 `b2b-chat-reply` JSON（按末条用户消息：含 `human|人工` → needsHuman；含 `price|价格|报价` → intent=PRICING、needsHuman；提到目录里的 ref → citedRefs；否则普通回答，语言按中文字符判断）；标记 `B2B chat summarizer` → 固定结构总结（引用消息条数）；标记 `B2B chat translator` → `[EN] ` / `[ZH] ` 前缀。

- [ ] 测试：历史顺序与哈希、历史里带邮箱被拦、`500 totes to place an order` 在 CONVERSATION 放行而 STRICT 仍拦、未登记技能用 CONVERSATION 被拒、`publicVariables` 越权被拒、旧两处调用行为不变、mock 测试。
- [ ] 实现并提交。

### Task 4: 网关 b2b-api 主机与部署脚本

**Files:** `deploy/docker/nginx/templates/*.template`、`render-gateway.sh`、`proxy.inc`、`compose.yaml`、`scripts/lib/deploy-common.sh`、`scripts/deploy-prod.sh`、`deploy/env/prod-b2b.env`（与 `prod.env` 的一致性按现有测试）、`scripts/ops/gateway-domain-check.sh`、`scripts/test_gateway_routes.py`、`scripts/test_deploy_domains.py`、`scripts/test_deploy_prod_profile.py`、`docs/runbook/{domains,b2b-site}.md`。

**Produces:** `SHOP_HOST_B2B_API`（`b2b-api.$suffix`）：只放 `/api/b2b/`，其余 404；`…/chat/sessions/{id}/events` 关闭缓冲、`proxy_read_timeout 900s`；后台主机的 `/api/admin/v1/chat/sessions/{id}/events` 同样；其他主机不放 `/api/b2b/` 且剥掉 `X-Edge-Key`、`X-Edge-Client-IP`；该主机 `client_max_body_size 12m`。legacy 端口（8000 / 8001、dev 用的买家入口）不放 `/api/b2b/`；dev 直连后端端口走边缘密钥。`deploy-prod.sh --profile b2b`：证书主机加 b2b-api、就绪与冒烟改用 admin 与 b2b-api 主机（不用 www）、必填 `B2B_EDGE_KEYS`、`TURNSTILE_*`、`B2B_MAIL_*`、`B2B_ALLOWED_ORIGINS`。

- [ ] 测试（脚本测试先补）→ 实现 → `python3 -m unittest` 相关全过 → 提交。

### Task 5: 采购商、询盘、商机生成（b2b 领域）

**Files:** 迁移 `…463__b2b__inquiry_opportunity.sql`、`…464__user__b2b_data_inventory.sql`；`modules/b2b` 新增 `api/{B2bGuardApi,InquiryApi,ContactAuthApi,ContactApi,AttachmentApi}`、`domain/{InquiryType,OpportunityStatus,OpportunityActionPolicy,CompanyDedup,AttachmentSniffer,FreeMailDomains}`、`application/*`、`infrastructure/*`；`events/b2b/{InquirySubmitted,OpportunityCreated,OpportunityStatusChanged,QuoteSent}`；`b2b/package-info` 加 `user :: api`、`notification :: api`；`JobCatalog`。

**表：** `b2b_company`、`b2b_contact`、`b2b_contact_token`、`b2b_inquiry`、`b2b_inquiry_item`、`b2b_attachment`、`b2b_opportunity`（no 唯一、status、queue SALES / OTHER、owner_id、source、market、next_follow_at、first_followed_at、chat_session_id 唯一可空、merged_into、close_reason、version）、`b2b_opportunity_event`、`b2b_assign_rule(category_id, staff_id)`、`b2b_sales_rotation(staff_id, last_assigned_at)`、`b2b_quote`、`b2b_quote_line`（T7 用）。

**Produces:**
- `B2bGuardApi.requireHuman(String turnstileToken, String ip)`（Turnstile 未启用则放行；启用而失败 → `B2B_HUMAN_CHECK_FAILED`）；`siteKey()`；`assess(RiskScene, email, ip)` → BLOCK 抛 `B2B_SUBMIT_BLOCKED`，CHALLENGE 视为需重新过 Turnstile。
- `InquiryApi.submit(SubmitInquiryCommand) → InquiryReceipt(inquiryNo, opportunityNo)`；`SubmitInquiryCommand(requestId, source FORM|CHAT|MANUAL, InquiryType type, company, contactName, email, phone, market, quantityNote, message, productNote, List<String> listingSlugs, List<String> uploadTokens, language en|zh, sourcePage, Map<String,String> utm, consentVersion, Long contactId, Long chatSessionId, String ip)`。`requestId` 唯一键幂等；slug ≤ 30、只认已发布的、按库重取标题与 ref；未发布的进 `productNote` 提示不报错。类型编码 `WHOLESALE, CUSTOM_OEM, RETAIL_CHANNEL, DISTRIBUTION, SUPPLIER_BRAND, OTHER`；后两种 queue=OTHER。
- 已有联系人：复用；表单与资料不同的字段存 `b2b_inquiry.contact_diff` 密文，不改联系人；未验证联系人同样不覆盖。公司去重键 = 规范化名称 + 企业邮箱域名（免费邮箱域名不去重）。
- 会话 24 小时内同 `chatSessionId` 已有商机 → 并入并加事件。
- 负责人：首个商品类目规则 → 轮转有 `b2b:opportunity` 且没有 `b2b:opportunity-lead` 的 ACTIVE 员工 → 没有则轮转 lead → 没有则空。
- `ContactAuthApi.requestLink(email, language, ip)`（不透露存在与否，60 秒冷却）、`consume(token) → ContactSession(contactId, displayName)`（一次性、30 分钟、条件更新；成功即 ACTIVE）；链接 `{siteUrl}/account#t={token}` / `/zh/account#t=`（片段不进服务端日志）；`shop.b2b.public-url`（缺省站点 URL）。
- `AttachmentApi.upload(fileName, bytes, ip) → UploadReceipt(uploadToken, fileName, size)`：PDF / PNG / JPEG / WebP / XLSX / DOCX 按文件头与 zip 内 `[Content_Types].xml` 判定，zip 限条目数与解压大小；私有 key `b2b/attachment/…`；`b2b.attachment-purge` 任务清 24 小时未引用；`read(attachmentId, operator)` 给后台。
- 邮件：确认信提交后发（事件监听）；员工新商机信发负责人（无则所有 lead）。
- [ ] 测试：Review Focus 2、3；幂等、并发同 requestId、去重、免费邮箱、OTHER 队列、分派四级、令牌重放 / 过期 / 并发消费、附件伪装与 zip 炸弹、密文落库。
- [ ] 实现并提交。

### Task 6: 买家接口（web-b2b）

**Produces:** `POST /inquiries`（Idempotency-Key 必填、honeypot 字段 `website` 非空 → 假装成功不落库、Turnstile、风控、限频）、`POST /uploads`（multipart 单文件，Turnstile 或已登录，限频）、`POST /auth/link|consume|logout`、`GET|PUT /me`、`GET /me/inquiries`、`GET /me/inquiries/{no}`、`GET /me/quotes/{no}/pdf`（T7 实现领域侧，本任务先建接口形状并在 T7 接上）。买家状态 `RECEIVED|IN_PROGRESS|QUOTED|CLOSED`。未登录看 `/me` → 401。联系人被匿名化 → 会话即刻失效（每次请求核对联系人状态）。会话空闲 30 天、绝对 90 天。错误码全部中英文。
- [ ] `app/src/test/.../B2bBuyerHttpIntegrationTest`：全流程、越权 404、重复提交同号、开关关 404、限频 429、邮箱枚举不可区分（响应体与耗时量级）、上传超限 413。
- [ ] 实现、`b2b.json` 快照、提交。

### Task 7: 商机、报价、提醒、合并、匿名化、导出（领域 + web-admin）

**Produces:** `/api/admin/v1/b2b/opportunities`（列表筛选、详情、状态、转交、备注、下次跟进、合并、重开、手工建）、`/opportunities/{no}/contact/reveal`（`b2b:contact`，理由必填，审计 `b2b:contact:view`，7 年留存表）、`/opportunities/{no}/attachments/{id}`（流式 `Content-Disposition: attachment`，`application/octet-stream`，`nosniff`）、`/opportunities/{no}/quotes`（建版本、改草稿、PDF 预览、发送）、`/opportunities.csv`、`/assign-rules`、`/contacts/{id}/anonymize`（lead + contact）、`/inquiries/pending-count` 并入 `B2bTodoCounts`（`B2B_OPPORTUNITY_NEW`、`B2B_FOLLOW_DUE`、`B2B_OTHER_INQUIRY`）。`OpportunityActionPolicy.actions(status, isLead)` 是唯一判定，详情返回可用动作。
- 状态迁移：`NEW→FOLLOWING→QUOTED→SAMPLING→NEGOTIATING→WON|LOST`，前进可跳级；任一未关闭 → `LOST|INVALID` 必填原因；关闭后 lead 可重开到 `FOLLOWING`。发送报价自动置 QUOTED（若在其前）。
- 报价：金额 `Money`，数量正整数，行小计与总计由后端算；`DRAFT→SENT` 后锁定，新改动出新版本；买家只见 SENT 的最新版与历史版；PDF 用 PDFBox 嵌入 Noto Sans SC（OFL，静态 400 字重，子集到 GB2312 + Latin，放 `modules/b2b/src/main/resources/fonts/`，附 LICENSE 与再生成说明），语言跟联系人语言。
- 任务：`b2b.follow-remind`（到期跟进与 4 小时未首次跟进，每条每次到期只提醒一次，`MANUAL_DENIED`）、`b2b.retention`（24 个月无往来匿名化）。
- 匿名化：清联系人、公司名（仅此一名联系人时）、留言、差异、附件对象、聊天（发 `events.b2b.ContactAnonymized`，T11 消费），保留统计；会话立即失效。
- [ ] 测试：状态机全表、越权（业务员看别人商机 404）、合并可追溯、报价并发锁定、金额精度、PDF 中文可提取文本、CSV 掩码与公式注入、匿名化后各处查不到明文。
- [ ] 实现、admin openapi、提交。

### Task 8: 后台页面

`frontend/admin-web/src/pages/b2b/`：`OpportunitiesPage`、`OpportunityDetail`（规格 §5.3 版式）、`QuoteEditor`、`AssignRulesPage`；菜单 `商机` `/b2b/opportunities`（`b2b:opportunity|b2b:opportunity-lead`）、`分派规则` `/b2b/assign-rules`（lead），放在 B2B 组最前 / 最后；`menu.test.tsx` B2B 用例按新增项更新；图片空态、加载失败、乐观锁冲突提示沿用步 1 组件；http 域名下不用 `crypto.randomUUID`（用 `randomUuid`）。
- [ ] vitest + lint + typecheck + build，提交。

### Task 9: 站点：Function、询盘表单、账户页、隐私

站点仓库 `~/works/voyageseek` 的 `b2b` 分支（开独立 worktree）。
- `functions/api/[[path]].ts`：只转发 `/api/b2b/v1/*`；`API_ORIGIN`、`EDGE_KEY` 环境变量缺失 → 503 JSON `{code:"B2B_API_UNAVAILABLE"}`；GET / POST / PUT；体积 ≤ 12 MB；剥离客户端 `X-Edge-*`、`X-Forwarded-*`、`CF-*`、`Host`；加 `X-Edge-Key`、`X-Edge-Client-IP`（取 `CF-Connecting-IP`）；流式直通；`Set-Cookie` 原样；响应 `Cache-Control: no-store`、`X-Content-Type-Options: nosniff`；重定向不跟随；`public/_routes.json` 只含 `/api/*`；单测直接构造 Request。
- 表单：`inquiry_type` 选项加 value 编码；`?slug=&ref=`；清单带入（有摘要、可移除）；honeypot `website`；UTM（会话内首次落地保存）；附件控件（`GET /config` 说可用才显示）；Turnstile（有 siteKey 才加载）；提交用一个保存到 `sessionStorage` 的幂等键，成功才清；成功显示询盘号；失败保留内容 + 重试 + “用邮件发送”；`/config` 不可用或未开 → 现有 mailto 流程不变。
- `/account`、`/zh/account`：noindex、不进 sitemap；登录链接、确认页（读 `#t=` 后立即从地址栏抹去，按钮 POST 消费）、询盘列表与详情、报价下载、改资料、退出；入口在询盘成功块与页脚（页脚链接只在 JS 读到 `accountEnabled` 后注入，SSR 不变）。
- CSP：`script-src`、`frame-src` 加 `https://challenges.cloudflare.com`。隐私页中英文改 collect / use / share / cookies / retention / rights；`DESIGN.md` 补 `/account` 说明；`check-parity` 支持 `newPages`（必须带 reason，未用到报错）。
- 测试改动（设计已批准的行为）：`render` 72→74 页、`headers` 的 CSP、`checks` 的 parity 新机制、`e2e` 询盘成功 / 失败 / 兜底（`page.route`）。
- [ ] `npm run check` 全过，提交到 `b2b`，**由总控推送**。

### Task 10: 步 2 演示

`scripts/b2b_flows.py`（步 1 风格）+ `wrangler pages dev`（站点 devDependency 或 `npx`，`.dev.vars` 忽略）对 dev 后端：选品清单 → 询盘 → Mailpit 验证信 → 账户 → 商机 → 跟进 → 报价 PDF → 买家可见；断后端邮件兜底；重复提交；截图检查 1280 / 390、中英文。记录 `docs/demos/b2b-step2/`。

### Task 11: 聊天领域与买家接口

迁移 `…480__chat__core.sql`、`…481__config__chat_settings.sql`。表 `chat_visitor`、`chat_session`、`chat_message`、`chat_event`、`chat_summary`、`chat_agent_presence`、`chat_setting`。
**Produces:** `chat.api.{ChatBuyerApi, ChatAgentApi, ChatSessionQueryApi, ChatKnowledgeSource, ChatPresenceApi}`；`ChatSessionStatus {NEW, WAITING_HUMAN, HUMAN_ACTIVE, AI_ACTIVE, MESSAGE_ONLY, CLOSED}`、`ChatSender {BUYER, AI, AGENT, SYSTEM}`；`ChatRoutingPolicy`（纯函数，规格 §6.1–6.2 全部规则）；`ChatStreamHub`（Redis 频道 `shop:chat:wake` 只带会话号；收到唤醒或每 3 秒按 seq 读库补齐；心跳 15 秒；单连接 10 分钟后正常结束；每会话每访客 ≤ 5 连接）。
- web-b2b：§8 的聊天接口；访客 Cookie `SHOP_B2B_VID`（HttpOnly、SameSite=Lax、90 天，库存哈希）；建会话过 `B2bGuardApi.requireHuman`；`clientMessageId` 幂等；≤ 4000 字；限频；`contact` 走 `InquiryApi.submit(source=CHAT)` 后 `ChatBuyerApi.attachOpportunity`；登录后绑定联系人（同浏览器访客会话）；`GET /config` 接上 `humanOnline`、`businessHours`。
- 步 3 没有 AI：`chat.ai` 关或 AI 不可用且无坐席 → MESSAGE_ONLY（收留言、置待跟进、员工待办 `CHAT_PENDING` + 邮件，10 分钟去重）。
- 任务：`chat.route`（等待超时、坐席离线、闲置 30 分钟关闭，10 秒）、`chat.retention`。离线邮件 `B2B_CHAT_REPLY_OFFLINE`（联系人已验证且买家 5 分钟无连接，30 分钟去重）。消费 `events.b2b.ContactAnonymized`。
- 事件 `events.chat.{ChatSessionClosed, ChatHandoffRequested, ChatSummaryReady}`。
- [ ] 测试：路由全表、Review Focus 4、幂等、越权（别人的会话 404）、Redis 停掉仍能收到、重启续传、密文落库、匿名化与 90 天删除。
- [ ] 实现并提交。

### Task 12: 坐席台（web-admin + 页面）

`/api/admin/v1/chat/**`（`chat:agent`：在线状态 / 心跳 30 秒、队列、接起、接管、发消息、结束、转交、清待跟进；`chat:manage`：查看全部、设置营业时间与队列）。查看自己没接待过的会话原文写审计 `chat:transcript:view`。页面 `frontend/admin-web/src/pages/chat/{ChatDeskPage,ChatSettingsPage}`：队列（5 秒轮询）+ 会话（SSE，失败改 5 秒轮询）+ 右侧买家上下文（商品、选品清单、商机链接）；菜单 `在线接待`、`聊天设置`；商机详情加“查看原始对话 N 条”“接入聊天”。
- [ ] 后端集成测试 + vitest，提交。

### Task 13: 站点聊天组件

`src/scripts/convo/*`（并入唯一 bundle），DOM 全由 JS 创建，`GET /config` 的 `chatEnabled` 才出现；类名前缀 `convo-`（不含 chat；`body.has-chat-launcher` 只在启用后加）；版式守 `DESIGN.md`；首屏标明“AI 助手，可要求人工”（AI 关时为“在线留言 / 人工客服”）与隐私链接；SSE + 断线补齐 + 5 秒轮询降级；上下文卡（商品、清单）；快捷问题；联系方式卡片；原文 / 译文切换；最小化 / 关闭 / 重开；移动端不遮挡 `mobile-product-bar`；键盘与读屏（`role=log`、焦点管理、Esc）；不用 `innerHTML`。
- [ ] `npm run check`（e2e 用 `page.route` 与本地 SSE 桩），提交。

### Task 14: AI 接待、总结、翻译

迁移 `…500__agent__b2b_chat_prompts.sql`、`…501__chat__ai.sql`。`modules/chat`：`ChatPiiScrubber`、`ChatReplyRules`、`ChatAiResponder`、`ChatSummarizer`、`ChatTranslator`、`ChatCatalogPrompt`；`b2b`：`application/B2bChatKnowledge implements ChatKnowledgeSource`（复用 `SnapshotReader`：已发布目录英文精简字段按 ref_no 排序 + 已发布知识库，版本 = 内容哈希，缓存 60 秒；不含价格、货源；`terms.moqQty`、`customization` 可带）。
- 触发：AI_ACTIVE 收到买家消息，提交后在虚拟线程执行；认领列 `ai_claim_seq` / `ai_claim_until` 条件更新防双答；20 秒外层超时；写回时再核对状态仍 AI_ACTIVE 且没有更新的买家消息，否则作废；`chat.route` 扫描卡死认领。
- 输入、输出检查、重试一次、固定文案、轮数上限、转人工与卡片规则严格按 §6.2、§7.2、§7.3；`agent.suggest-only` 开或 `chat.ai` 关即停答转留言。
- 总结（中文结构化，§7.5 字段，版本保留，有新消息才重做）：触发生成商机 / 转人工 / 关闭 / 闲置 30 分钟；`ChatSummaryReady` → b2b 时间线事件。
- 翻译：坐席打开或接管时补译，人工会话逐条；术语表；`chat.translate` 关则不译；失败标注。
- [ ] 测试：§7.3 每条规则正反例、Review Focus 5、注入 / 追价 / 问货源 / 越权、脱敏还原、超预算 / 拒答 / 超时 → 固定文案、总结失败不影响商机。
- [ ] 实现并提交。

### Task 15: 后台接入、评测、指标

`evals/b2b-chat-reply` ≥ 30、`b2b-chat-summary` ≥ 10、`chat-translate` ≥ 10（放 `modules/chat/src/test/resources/evals/`，录制输出 + 规则检查；另写 `scripts/b2b/run_chat_eval.py` 供真实 Key 到位后手工跑，缺 Key 明确退出）；坐席台显示总结、译文切换、发送前译文预览、AI 引用；商机时间线显示总结与原始对话（原文 / 译文）；`GET /api/admin/v1/b2b/reports` + 页面：商机漏斗、来源、首次响应时长、会话数、AI 解决率、转人工率；知识库水位（目录 + 知识库估算 token，60,000 提示）；告警：询盘 5xx、AI 连续失败 5 次、待处理留言超 30 分钟（Loki 规则 + runbook `docs/runbook/b2b-chat.md`）。
- [ ] 测试并提交。

### Task 16: 站点 AI 状态

AI 正在输入、AI 回答的免责声明与引用商品链接（由 ref 生成的本站路径）、转人工按钮、联系方式卡片触发、英文原文附注、MESSAGE_ONLY 文案；e2e。

### Task 17: 全链路演示、终审、收尾

dev 打开全部开关 + `wrangler pages dev`：§11 步 3、4 验收逐条（双方实时收发、断网续传、接管、无人留言、越权、mock AI 接待 → 转人工 → 商机 → 总结 → 原始对话）；真实浏览器走查截图；`docs/demos/b2b-step{3,4}/`；设计页、主文档、design-changes、handoff、runbook 同步；待用户事项（Tunnel、Turnstile、Pages 变量、发信、Anthropic Key、服务器、切 master）列清单。
