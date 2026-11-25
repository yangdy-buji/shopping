# 买家接口契约（/api/b2b/v1，站点与后端都以此为准；不一致处先改这里）

> 字段类型与可空以 `frontend/api-client/openapi/b2b.json` 为准（本页与它不一致就是缺陷，两边一起改）；本页写 JSON Schema 表达不了的语义（顺序、幂等、错误码、时限）。`?` = 请求里可以不带或为 null，`|null` = 响应里可能为 null。站点在另一个仓库（voyageseek）。

通用：JSON UTF-8；错误 `{code, message, details?, traceId}`（HTTP 状态按类别）；`Accept-Language: en-US | zh-CN`。写请求带头 `X-XSRF-TOKEN`＝Cookie `XSRF-TOKEN`（任意 GET 会下发，站点先调 `GET /config`）。时间 ISO-8601 UTC。id、编号都是字符串。开关关着的接口 404 `COMMON_NOT_FOUND`。

## GET /config
`{inquiryEnabled, accountEnabled, chatEnabled, aiEnabled, humanOnline, businessHours: null | {timezone, days:[{day:"MON",open:"09:00",close:"18:00"}], nextOpenAt|null}, turnstileSiteKey: string|null, consentVersion, uploadMaxBytes, uploadMaxFiles, signedIn: boolean}`。`aiEnabled` 最多 30 秒前、`humanOnline` 与 `businessHours` 最多 5 秒前的值；开关本身不缓存。

## POST /inquiries  头 `Idempotency-Key`（必填 `[A-Za-z0-9_-]{8,64}`）
请求 `{type:"WHOLESALE|CUSTOM_OEM|RETAIL_CHANNEL|DISTRIBUTION|SUPPLIER_BRAND|OTHER", company, contactName, email, phone?, market, productNote?, quantityNote?, message, listingSlugs?:[≤30], uploadTokens?:[≤5], language:"en|zh", sourcePage?, utm?:{source?,medium?,campaign?,term?,content?}, consentVersion, consent:true, turnstileToken?, website?（honeypot，空）}`
长度：company 160、contactName 80、email 254、phone 40、market 120、productNote 300、quantityNote 200、message 4000、sourcePage 500、utm 各 120。
201 `{inquiryNo, accountEnabled}`。honeypot 命中也回 201 形状（随机号，不落库）。同 Key、同样内容重放回同一号，不再过人机验证（换网络、登录后、令牌已用过或没带都一样；内容比较不含 turnstileToken、website、sourcePage、utm、language、consentVersion）。Idempotency-Key 缺失或格式不对 400 `COMMON_INVALID_ARGUMENT`；处理中 409 `COMMON_IDEMPOTENCY_IN_PROGRESS`；同 Key 换内容 422 `COMMON_IDEMPOTENCY_KEY_REUSED`（也在人机验证之前判）。已登录也要 turnstileToken。同邮箱（已登录按联系人）每个 UTC 日 20 条（登录链接 20 次），超过 429。请求体超过 256 KB 413 `COMMON_INVALID_ARGUMENT`（除上传外所有接口）；请求体不是 JSON 415（T6 补）。

## POST /uploads  multipart 字段 `file`，可选 `turnstileToken`（匿名必带，已登录不用；同时处理的上传太多 429 + Retry-After；T6 补）
201 `{uploadToken, fileName, size}`。413 `B2B_UPLOAD_TOO_LARGE`，400 `B2B_UPLOAD_TYPE`。提交询盘时上传令牌过期、用过或不存在：400 `B2B_UPLOAD_INVALID`（T5 补）。人机验证没过 422 `B2B_HUMAN_CHECK_FAILED`，风控拒绝 403 `B2B_SUBMIT_BLOCKED`，字段不合法 400 `COMMON_INVALID_ARGUMENT`（details.field）。

## 登录
- `POST /auth/link` `{email, language, turnstileToken?}` → 202 `{cooldownSeconds}`（是否存在响应相同）
- `POST /auth/consume` `{token}` → 200 `{displayName}` 并建会话；失效 400 `B2B_LINK_INVALID`
- `POST /auth/logout` → 204（没有会话也 204；账户开关关着 404，T6 补）
- 邮件链接 `{publicUrl}/account#t={token}`、`{publicUrl}/zh/account#t={token}`

## 账户（需会话，否则 401 COMMON_UNAUTHENTICATED）
- `GET /me` `{displayName, email, phone|null, company, market|null, language}`；`PUT /me` `{displayName, phone|null, company, market|null, language}`（邮箱不可改）
- `GET /me/inquiries?page=1&size=20` `{items:[{inquiryNo, type, status:"RECEIVED|IN_PROGRESS|QUOTED|CLOSED", createdAt, itemTitles:[…], hasQuote}], total}`
- `GET /me/inquiries/{no}` `{inquiryNo, type, status, createdAt, market, productNote|null, quantityNote|null, message|null, items:[{slug, refNo, title:{en,zh}}], attachments:[{fileName,size}], quotes:[{quoteNo, version, currency, total, sentAt, validUntil|null, pdfUrl:"/api/b2b/v1/me/quotes/{quoteNo}/pdf"}], chatSessionId|null}`（留言等匿名化后为 null）
- `GET /me/quotes/{quoteNo}/pdf` application/pdf，attachment

## 聊天（chatEnabled）
访客 Cookie `SHOP_B2B_VID`（HttpOnly）。
- `POST /chat/sessions` `{language, page, listingSlug?, listSlugs:[≤30], turnstileToken?}` → 201 `Session`；已有未关闭的会话直接回 200 那一条
- `GET /chat/sessions/current` → 200 `Session` 或 204
- `POST /chat/sessions/{id}/messages` `{clientMessageId, text(≤4000), context?:{page, listingSlug?}}` → 201 `Message`（重放回同一条）
- `GET /chat/sessions/{id}/messages?after={seq}&limit=100` → `{items:[Message], session: Session}`
- `GET /chat/sessions/{id}/events?after={seq}` SSE：`event: message` data=Message（id 行＝seq）；`event: session` data=Session；`event: ping` 每 15 秒；服务端 10 分钟正常结束
- `POST …/handoff` → 200 Session；`POST …/close` → 204
- `POST …/contact` `{company, contactName, email, market, consent:true, consentVersion, turnstileToken?}`，头 Idempotency-Key → 201 `{inquiryNo}`
`Session {id, status:"NEW|WAITING_HUMAN|HUMAN_ACTIVE|AI_ACTIVE|MESSAGE_ONLY|CLOSED", language, aiPending:boolean, agentName|null, contactSubmitted:boolean, showContactCard:boolean, lastSeq, reopenUntil|null}`
`Message {seq, sender:"BUYER|AI|AGENT|SYSTEM", systemCode|null, text, language, translations:{en?,zh?}, originalText|null, citations:[{refNo,slug,title:{en,zh}}], createdAt, clientMessageId|null}`。SYSTEM 消息用 systemCode（WAITING, AGENT_JOINED, AGENT_LEFT, AI_TAKEOVER, NO_AGENT, MESSAGE_SAVED, CLOSED, REOPENED, AI_UNAVAILABLE），text 为按会话语言渲染的文案。

补充（2026-11-25）：
- `POST /chat/forget` → 204：清 SHOP_B2B_VID 并作废该访客凭证（幂等）。
- `GET /chat/sessions/current` 不算在线 / 已读；在线只认 SSE 与 GET messages。站点收起面板时用它低频查未读。
- 已登录的会话在后台更正了联系人邮箱后立即失效（同匿名化）：之后的请求按未登录处理，SSE 最多 30 秒内结束；用新邮箱重新登录（b2b-#37）。
- 同一来源 IP 当日的 AI 轮数用完（缺省 200，IPv6 按 /64）时转人工或留言，表现同 AI 不可用（b2b-#38）。
- 坐席消息先译后推；失败则 translations 为空，不重推给买家。
