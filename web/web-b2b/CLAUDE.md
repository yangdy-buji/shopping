# web-b2b — B2B 贸易站买家接口 /api/b2b/v1

> 规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §8（接口）、§5.1（会话）、§10（环境）。站点在另一个仓库，经 Pages Function 同源转发。

## 职责
站点的公开接口：运行时配置，随后续任务加入询盘、附件、邮件链接登录、买家账户、聊天。只做入参校验、限频、幂等与转交，不写业务规则。

## 包结构
- `EdgeKeyFilter`（注册在 `B2bWebConfiguration`，order +20：TrustedProxyFilter、安全头之后，会话与 CSRF 之前）：`X-Edge-Key` 与 `shop.b2b.edge-keys`（`B2B_EDGE_KEYS`，逗号分隔最多 2 把，每把至少 32 字符）常量时间比较；没配或不合规（启动打 ERROR `B2B_EDGE_KEYS_INVALID`，整组作废，不影响零售启动）503 `B2B_EDGE_UNAVAILABLE`，不匹配 404
- `EdgeClient.ip`：本模块取来源 IP 的唯一入口；只有密钥正确时才信 `X-Edge-Client-IP`，且必须恰好一个合法 IP
- `B2bRateLimiter`（Redis 固定窗口，Redis 不可用放行）、`B2bIdempotency`（`caller(request)`：联系人 `b2b:{id}`，匿名 `v:{IP 的 HMAC}`；限频键同样用 `SecurityKeys.hmacKey`）
- `B2bConfigController`：`GET /api/b2b/v1/config`，no-store；`humanOnline`、`businessHours` 取自 `ChatPresenceApi`（聊天没开放时为 false / null）
- `B2bChatController`：`/api/b2b/v1/chat/sessions/**`（步 3）；开关 `chat.enabled` 关着一律 404；SSE 用 `SseEmitter` 接 `ChatBuyerApi.stream`，`X-Accel-Buffering: no`。`POST …/contact` 等 b2b 询盘接口合入后加
  - 每个聊天接口：开关 → 按 IP 限频 → `identify`（可能换发 Cookie）→ 核归属 → 按会话限频（解析后的号）
- `B2bVisitorCookie`（`SHOP_B2B_VID`，HttpOnly、Lax、90 天，Secure 跟随 `shop.security.secure-cookies`；`clear()` 给登出用）；`HumanChecks`（取端口 `HumanCheck` 的实现；没有实现而 Turnstile 已启用时拒绝，不放行）

## 规则
- 会话 Cookie `SHOP_B2B_SID`，主体 `SessionPrincipal.B2B_CONTACT`；须登录的接口标 `@B2bContactOnly`，取联系人用 `Auth.b2bContact` / `b2bContactOptional`。买家与员工会话在这里等于没登录，越权一律 404。
- CSRF 没有豁免，匿名写也要令牌；写请求另校验 Origin（`shop.b2b.allowed-origins`，填站点地址；空列表只在 `SHOP_ENV` 为 local / test / dev 放行，其余写请求 403 并启动告警）。`/config` 会下发令牌 Cookie。
- 文案按 Accept-Language 出中英文（`shop.i18n.b2b-locales`，按语言匹配：zh-HK、zh-TW 等归到 zh-CN，其余 en-US）。
- OpenAPI 分组 `b2b`，快照 `frontend/api-client/openapi/b2b.json`（只做契约比对，不生成前端类型）。

## 依赖的模块
`allowedDependencies = {"config :: api", "b2b :: api", "chat :: api", "user :: api"}`；pom 只列当前用到的（b2b、chat）。

## 归属的表
无。
