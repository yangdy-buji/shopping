# chat — 在线聊天

> B2B 步 3（人工聊天）；AI 接待在步 4。规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §6（聊天）、§7（AI 接待）；细化 b2b-#31。

## 职责
访客与坐席的聊天会话、转人工路由、消息传输、离线邮件、留存与匿名化；步 4 加 AI 接待、翻译与总结。

## 包结构
- `com.yuanyuan.chat.api`：对外接口（`@NamedInterface("api")`）
  - `ChatBuyerApi`（web-b2b）、`ChatAgentApi` / `ChatSessionQueryApi` / `ChatPresenceApi`（web-admin）、`ChatPrivacyApi`（匿名化）
  - 端口：`ChatContactDirectory`（离线邮件收件人与联系人是否有效，b2b 实现）、`ChatKnowledgeSource`（步 4，b2b 实现）
  - 下行连接：`ChatStreamListener` / `ChatStreamSubscription`（传输无关，接口层接 SSE）；`ChatCaller` 是买家侧归属的唯一依据
- `domain`：`ChatRoutingPolicy`（路由纯函数，展示与执行共用）、`ChatAiAvailability`（AI 可用端口）、`ChatBusinessHours`、`ChatIdentity`
- `application`：`ChatWriter`（唯一写入口：锁会话行、`last_seq + 1`、系统消息、事件）、`ChatBuyerService`、`ChatAgentService`、`ChatQueryService`、`ChatPresenceService`、`ChatRoute`（到期处理）、`ChatStreamHub`、`ChatMails`、`ChatPrivacy`、`NoChatAi`（步 4 删除）
- `infrastructure`：各 Repository、`RedisChatWake`

## 关键规则
- 写消息先 `ChatWriter.lock`（SELECT … FOR UPDATE）再取 seq，买家、坐席、AI、系统消息都走 `ChatWriter.append`，否则 seq 顺序不等于提交顺序，断线补齐会漏。改完用 `save` 写回并在提交后唤醒。
- 路由只经 `ChatWriter.route` → `ChatRoutingPolicy`；首条买家消息才路由。截止时间以表字段为准：`chat.route` 扫表，写路径持锁用 `ChatRoute.settleOverdue`，读接口、SSE、接起用 `ChatRoute.settled` 读时判定。
- 下行：提交后本机唤醒 + Redis 频道 `shop:chat:wake`（只带会话号，虚拟线程里发），没有唤醒也每 3 秒按 seq 读库；配置 `shop.chat.stream.{poll,ping,max-life,seen-every,check-every,per-viewer,per-ip,buyer-total,staff-total,db-reads}`。同一会话同一 Lane 同一进度的连接合并成一次读（晚到的归下一批，不会拿到唤醒之前的快照）；每 30 秒复核 `Source.allowed` 与 `ChatStreamListener.allowed`；`onEnd` 总会调用。停机时先于 Web 容器断开。
- 归属（`ChatCaller`）：会话绑定了联系人只认同一联系人的登录；匿名只认访客令牌（库里只存 HMAC）自己的、没绑定的会话，已绑定联系人的令牌匿名时等于没有。每个请求先 `ChatBuyerApi.identify`：登录后首次带来的令牌在这里绑定并换发。越权、不存在、已匿名化一律 `CHAT_NOT_FOUND`。写路径锁行后再核一次归属。
- 登录绑定：先普通读访客的会话号，再逐个按主键锁；已由别的联系人提交过询盘的跳过。买家在线只由 SSE 与 `messages` 记（`touchSeen`），`current`、`send`、`open` 不算。
- 已登录建会话先锁 `chat_contact_lock`，再锁访客行。
- 不依赖 b2b（询盘、商机由 b2b 依赖 chat 的事件与接口），也不依赖 channel-open：建会话的人机验证由 web-b2b 先调 `b2b.api`。开关 `chat.enabled` 由接口层判（关着 404）。
- 正文、译文、总结一律 `SecretCipher` 密文；`masked_text` 是掩码文，只用它搜索。日志、事件、指标不出现明文；看不是自己接待的会话原文由接口层写审计 `chat:transcript:view`（`ChatSessionQueryApi.served`：正在接待，或已关闭且最后接待人是自己；历史列表的“我的”同一口径，SQL 在 `ChatSessionRepository.SERVED_BY`）。
- 坐席能做的事由 `ChatAgentApi.actions` 给（`ChatRoutingPolicy.agentActions`，与执行同一套 `decide`），页面不自己判。`ChatAgentApi` 的调用不要包进外层事务：接起先单独提交读时判定，接待上限要在锁到坐席行之后才读（外层先有一致性读就是旧快照）。
- 订阅 `events.b2b`（`B2bEventListener`）：`ContactAnonymized` 清名下会话与事件带的会话号；`InquirySubmitted` 记提交的联系人（`linked_contact_id`，不止一人为 0）并在会话没有商机时补挂；直接挂接（`attachOpportunity`）可换，重放与事件只用 `attachOpportunityIfAbsent` 的语义。建会话、绑定在 `chat_contact_lock` 内复核 `ChatContactDirectory.find` 有效，匿名化先拿同一把锁。
- `ChatActivity`：已登录或有商机的会话每个 UTC 日首次往来发一次（列 `activity_on`）。
- 邮件不在请求与事务里发：库列登记，`chat.mail` 条件更新认领后发。
- 任务：`chat.route`（10 秒）、`chat.mail`（20 秒）、`chat.retention`（每日，不开放手动；有商机的会话跳过，由 b2b 调 `ChatPrivacyApi`）。
- 权限 `chat:agent`（坐席）、`chat:manage`（敏感）；审计前缀 `chat:` 留存 1 年。开关 `chat.enabled`、`chat.ai`、`chat.translate` 默认关；参数 `chat.*` 在 V202612229460、V202612229481。

## 依赖的模块
notification、user 的 api 包（步 4 加 agent）；开关与参数经 common 的 `FeatureFlags` / `SysConfig`。

## 归属的表
`chat_visitor`、`chat_contact_lock`、`chat_session`、`chat_message`、`chat_event`、`chat_summary`、`chat_agent_presence`、`chat_setting`。

## 测试
单测 `ChatRoutingPolicyTest`（路由全表与不变式）、`ChatStreamHubTest`、`ChatBusinessHoursTest`；app `ChatIntegrationTest`（真实 MySQL 与 Mailpit）、`B2bChatHttpIntegrationTest`（真实 HTTP 与 SSE）、`B2bChatRedisDownIntegrationTest`（Redis 停掉）、`B2bChatLinkIntegrationTest`（与询盘、商机、联系人的接线）、`ChatDeskHttpIntegrationTest`（坐席台：权限、审计、接起并发、上限、SSE 复核）。
