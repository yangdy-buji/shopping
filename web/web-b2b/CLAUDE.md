# web-b2b — B2B 贸易站买家接口 /api/b2b/v1

> 规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §8（接口）、§5.1（会话）、§10（环境）。站点在另一个仓库，经 Pages Function 同源转发。

## 职责
站点的公开接口：运行时配置，随后续任务加入询盘、附件、邮件链接登录、买家账户、聊天。只做入参校验、限频、幂等与转交，不写业务规则。

## 包结构
- `EdgeKeyFilter`（注册在 `B2bWebConfiguration`，order +20：TrustedProxyFilter、安全头之后，会话与 CSRF 之前）：`X-Edge-Key` 与 `shop.b2b.edge-keys`（`B2B_EDGE_KEYS`，逗号分隔最多 2 把，每把至少 32 字符）常量时间比较；没配或不合规（启动打 ERROR `B2B_EDGE_KEYS_INVALID`，整组作废，不影响零售启动）503 `B2B_EDGE_UNAVAILABLE`，不匹配 404
- `EdgeClient.ip`：本模块取来源 IP 的唯一入口（按来源计 AI 轮数用 `trustedIp`，取不到可信的不计）；只有密钥正确时才信 `X-Edge-Client-IP`，且必须恰好一个合法 IP
- `B2bRateLimiter`（Redis 固定窗口，Redis 不可用放行）、`B2bIdempotency`（`caller(request)`：联系人 `b2b:{id}`，匿名 `v:{IP 的 HMAC}`；限频键同样用 `SecurityKeys.hmacKey`）
- `B2bConfigController`：`GET /api/b2b/v1/config`，no-store；`signedIn`、`turnstileSiteKey`（`B2bGuardApi.siteKey`）；`humanOnline`、`businessHours` 取自 `ChatPresenceApi`（聊天没开放时为 false / null），进程内缓存 5 秒（`shop.b2b.config-cache`，测试设 0），开关不缓存
- `B2bAccess`（MVC 拦截器，顺序 -100，早于 common 的 AccessInterceptor）：`@B2bFeature` 的开关关着 → 404（先于 401）；带采购商会话的请求核对 `ContactApi.sessionValid`（联系人 ACTIVE、会话代次一致，`B2bSessions`），不是就作废会话、按未登录继续；响应 no-store；异步分发（SSE 收尾）直接放行
- `B2bVisitor.contactId(request)`：允许匿名的接口判断是否已登录（账户开关关着一律匿名）；`B2bArguments`：入参错误（details.field）与邮箱计频键
- `B2bInquiryController`（询盘）、`B2bUploadController`（附件）、`B2bAuthController`（邮件链接登录）、`B2bMeController`（资料、询盘、报价 PDF）
- `B2bChatController`：`/api/b2b/v1/chat/sessions/**`（步 3，`@B2bFeature(chat.enabled)`）；SSE 用 `SseEmitter` 接 `ChatBuyerApi.stream`，`X-Accel-Buffering: no`，`SseListener.allowed` 核对开关与联系人有效；`POST …/contact` 与 `POST /inquiries` 同口径（另受 `b2b.inquiry`）
- `B2bChatForgetController`：`POST /chat/forget`，作废访客凭证并清 Cookie（不走 identify，不绑定、不登出）
- `B2bChatCaller`：聊天调用方（访客 Cookie + `B2bVisitor.contactId`），登录后首次带来的凭证在这里绑定并换发；`POST /inquiries` 用它取最近的会话
  - 每个聊天接口：开关（`B2bAccess`）→ 按 IP 限频 → `identify`（可能换发 Cookie）→ 核归属 → 按会话限频（解析后的号）
- `B2bVisitorCookie`（`SHOP_B2B_VID`，HttpOnly、Lax、90 天，Secure 跟随 `shop.security.secure-cookies`；`clear()` 给登出用）

## 规则
- 买家接口契约：`api-contract.md`（本目录，与站点仓库共用的约定）。字段与可空以 `frontend/api-client/openapi/b2b.json` 为准，本页写语义；改接口三处一起改（代码、契约、快照），可空的字段标 `@Schema(nullable = true)`。
- 会话 Cookie `SHOP_B2B_SID`，主体 `SessionPrincipal.B2B_CONTACT`；须登录的接口标 `@B2bContactOnly`，取联系人用 `Auth.b2bContact` / `b2bContactOptional`。买家与员工会话在这里等于没登录，越权一律 404。
- CSRF 没有豁免，匿名写也要令牌；写请求另校验 Origin（`shop.b2b.allowed-origins`，填站点地址；空列表只在 `SHOP_ENV` 为 local / test / dev 放行，其余写请求 403 并启动告警）。`/config` 会下发令牌 Cookie。
- 文案按 Accept-Language 出中英文（`shop.i18n.b2b-locales`，按语言匹配：zh-HK、zh-TW 等归到 zh-CN，其余 en-US）。
- 询盘顺序：幂等重放 → 限频（已登录按联系人，匿名按 IP）→ `InquiryApi.findReplay`（入口记录不在了也认得出重试）→ 人机验证（登录了也要，令牌一次性只验一次）→ 风控 `assess`（到这里只剩黑名单与“人机验证没启用时的 429”）→ 同邮箱（已登录按联系人）每个 UTC 日的硬上限 → `submit`。honeypot 命中先过同样的限频，再回 201 形状的假号，指标 `shop.b2b.honeypot` + WARN。
- `B2bIdempotency`：记录存取失败只 WARN、照常执行，领域必须有唯一键兜底。
- 询盘的幂等调用方是固定值 `b2b-inquiry`、指纹与领域同一组字段（不含 turnstileToken、website、来源页、UTM）：换网络、登录后、刷新页面后重试同一个 Key 都回同一号，不再过人机验证。领域 `requestId` 就是 Key 本身。
- 按邮箱的计数放在人机验证之后，免得不花成本占满别人的次数。上限 `b2b.limit.inquiry-email-daily`、`b2b.limit.login-link-email-daily`（V202612229471，缺省 20）；其余限频键 `web.rate.b2b-*` 不开放。
- 请求 DTO 不加 Bean Validation：长度与格式由 b2b 领域校验，错误形状是 details.field。返回与会话里不放多余的个人信息（会话主体的 displayName 为 null）。
- 登录：`SessionLogin.logout` 再 `rotate` 再 `bind`（旧会话属性不残留），空闲 30 天、绝对 90 天，Cookie 持久 90 天（`SessionConfiguration.B2B_COOKIE_AGE`，登录时起算、不随访问顺延）；令牌无效不动现有会话。
- 上传：先按 `getSize()` 判 `b2b.upload.max-bytes` 再读进内存；`getBytes` 到落库之间最多 4 个并发（`Semaphore`，等 3 秒，拿不到 429 + Retry-After）。其余 `/api/b2b/**` 请求体上限 256KB（common `BodyLimitFilter`，在 `B2bWebConfiguration` 按前缀 `/api/b2b/`、豁免上传路径注册；没声明长度的也挡；变更 iteration-5 #855 从本模块移到 common 与开放接口共用），413。
- 413 由 `B2bUploadController` 映射（ErrorCategory 没有 413）；multipart 延迟解析（`resolve-lazily`），先判开关、限频再读请求体。12MB 上限只给上传接口，其他路径超过 1MB 的 multipart 由 app 的 `MultipartScopeFilter` 拒绝。
- 报价经 `b2b.api.BuyerQuoteApi`（可选注入，没有实现时列表为空、PDF 404）。PDF 接口不声明 `produces`；错误体一律 application/json（站点 Function 只放行 JSON、PDF、事件流）。
- 聊天（T11）接入时：`POST /inquiries` 的 `chatSessionId` 现在一律传 null，须在 `B2bInquiryController.submit` 里先核对会话属于这位访客再传。
- OpenAPI 分组 `b2b`，快照 `frontend/api-client/openapi/b2b.json`（只做契约比对，不生成前端类型）。

## 依赖的模块
`allowedDependencies = {"config :: api", "b2b :: api", "chat :: api", "user :: api"}`；pom 只列当前用到的（b2b、chat、user（只用 `RiskScene`））。

## 归属的表
无。
