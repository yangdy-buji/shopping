# chat — 在线聊天

> B2B 步 3（人工聊天）、步 4（AI 接待、总结、翻译）。规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §6（聊天）、§7（AI 接待）；细化 b2b-#31、#33、#34、#35、#36。

## 职责
访客与坐席的聊天会话、转人工路由、消息传输、离线邮件、留存与匿名化；AI 接待、翻译与总结。

## 包结构
- `com.yuanyuan.chat.api`：对外接口（`@NamedInterface("api")`）
  - `ChatBuyerApi`（web-b2b）、`ChatAgentApi` / `ChatSessionQueryApi` / `ChatPresenceApi`（web-admin）、`ChatPrivacyApi`（匿名化）、`ChatTranslationApi`（补译、发送前预览）、`ChatAiAdminApi`（会话 AI 状态、系统提示大小）、`ChatReportApi`（统计）
  - 端口：`ChatContactDirectory`（离线邮件收件人与联系人是否有效，b2b 实现）、`ChatKnowledgeSource`（AI 的公开知识，b2b `B2bChatKnowledge` 实现）
  - 下行连接：`ChatStreamListener` / `ChatStreamSubscription`（传输无关，接口层接 SSE）；`ChatCaller` 是买家侧归属的唯一依据
- `domain`：`ChatRoutingPolicy`（路由纯函数，展示与执行共用）、`ChatAiAvailability`（AI 可用端口）、`ChatBusinessHours`、`ChatIdentity`、`ChatReplyRules`（AI 输出检查第一层）、`ChatPiiScrubber`、`ChatLanguages`、`ChatHandoffKeywords`
- `application`：`ChatWriter`（唯一写入口：锁会话行、`last_seq + 1`、系统消息、事件）、`ChatBuyerService`、`ChatAgentService`、`ChatQueryService`、`ChatPresenceService`、`ChatRoute`（到期处理）、`ChatStreamHub`、`ChatMails`、`ChatPrivacy`；AI：`ChatAiResponder`（一轮回答）、`ChatAiRounds`（触发按会话去重：同会话只有一条线程在等安静期）、`ChatReviewer` / `ChatReviewVerdict`（第二层复核）、`ChatAiCalls`（限时与并发名额）、`ChatAiBreaker`、`ChatAiStatus`、`ChatPrompts`、`ChatCatalogPrompt`、`ChatTranslator`、`ChatTranslations`、`ChatSummarizer`；后台：`ChatAiAdmin`、`ChatReportService`、`ChatWatch`（待处理超时与预算用完的看护，随 `chat.route`）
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
- AI 接待（§7，b2b-#34）：触发只在 `ChatWriter.save`——AI_ACTIVE 且有没回的买家消息就在提交后起虚拟线程（买家消息、等待超时、坐席离线都覆盖），安静 `chat.ai.quiet-millis` 再认领。认领是条件更新（`ai_claim_seq` / `ai_claim_try`），更新的买家消息可以取代旧认领。写回前锁行复核：仍 AI_ACTIVE、没有更新的买家消息、认领还是自己的、开关仍开，否则作废。触发丢了由 `chat.route` 扫描补，试够两次转不可用。
- `ai_*`、`summary_*`、`translation_rev` 列不在 `ChatSessionRepository.update` 的整行写回里，只有各自的条件更新；加列照此办。
- 路由的“AI 可用” = `ChatAiAvailability.available()` 且会话、访客轮数没到上限（`ChatWriter.aiUsable`）；缺后一半会在 AI 与留言之间来回跳。
- 按来源 IP 的每日 AI 轮数（b2b-#38）：`ChatAiIpQuota`（Redis `shop:chat:ai-ip:*`，只有 HMAC，两天过期，故障放行），`chat.ai.ip-daily` 0 = 不限。IP 随 `SendCommand.clientIp` 进来，在事务之前记到会话，AI 那一轮按会话取；不要落库、不要进日志。
- AI 回答过**两层检查**才发（b2b-#35，两层看的都是最终要发的文字）：
  - 第一层 `ChatReplyRules`（代码硬底线；门面，规则在 `ReplyLinks` / `ReplyText` / `ReplyBasis` / `ReplyAssertions` / `ReplyNumbers` / `ReplyForbidden`，iteration-5 #872）：归一（`ChatText`）→ 小分句；每个数字要么紧跟允许的单位、要么与知识库或**被引用商品**的肯定原文一致（`ChatClaims`；金额限定词、认证主语也要对上）；具体日期、免费、库存、认证的明示词、声称已执行的动作（含被动、省略主语）、货源产地（按句式，不枚举城市）、内部词、联系方式。它**拦不住换一种说法的承诺**，也不为此加词：误杀要低。反例 `src/test/resources/chat-reply-rules/blocked.tsv`、正例 `safe.tsv`，改规则先加例子。英文按词表 `src/main/resources/chat/english-words.txt` 的占比判。
  - 第二层 `ChatReviewer`（模型，LIGHT）：判定任一为真、超时、出错、拒答、输出不合法、预算、熔断都按没过；**必经，不要加开关或“失败放行”**。时间够（剩 10 秒）就重写一次；剩不到 2 秒不发起（不计熔断），仍不过发固定文案 + 转人工，会话事件记 `BLOCKED`，明细看指标 `shop.chat.ai.review{result}`。复核的 `reason` 不进日志、不回传给模型。样例 `src/test/resources/evals/b2b-chat-review`（output 是手写的）。**真实模型评测通过前 `chat.ai` 不开。**
  - 复核看到的就是要发出去的：送审前只把知识库公开邮箱换成固定词（`ChatReplyRules.forReview`），**不要脱敏后送审**（被脱敏吞掉的字买家看得到、复核看不到）；其余像联系方式的（`ChatPiiScrubber.found`、`@`）第一层按 `CONTACT` 拦。尖括号（含全角、形近的）一律转义，买家的话只送最后 2000 字。
  - 给买家的文字不还原任何占位（`ChatPiiScrubber.generic`）。AI 没有任何工具，固定文案 `CHAT_AI.*` 以 AI 消息落库（不加 `ChatSystemCode`，站点只认已有的）。
- 其他语言：模型先给英文，过检查后翻译（`chat.translate` 关或译不成给英文），`originalText` 放英文；不放进 `translations.en`（站点会默认显示它）。
- 给模型的文字先过 `ChatPiiScrubber`（每次调用一个实例，给员工的还原）；它的范围必须不小于 `PiiGuard` CONVERSATION（`ChatPiiGuardParityTest` 守）。占位符原样送翻译会被当成伪造的改掉，要先还原再交给 `ChatTranslator`。
- 总结：生成商机、转人工、关闭登记 `summary_due_at`，闲置 30 分钟由扫描补，`chat.summary` 做；有新消息才重做，版本保留；写回锁会话行，与匿名化互斥；`summary_req` 防途中新登记被清。chat.ai 最近一次打开（`FeatureFlags.enabledSince`）、agent.suggest-only 最近一次关闭（`changedAt`，取晚的）之前的文字不给模型（总结与回答的历史都是）。写不进库同样计次，三次放弃。`chat.ai` 关或 `agent.suggest-only` 开时不登记、不发，已登记的清掉。
- 给买家的视图里只有坐席消息带 `translations`（`ChatViews`）；AI 消息只有回答自身与 `originalText`：给坐席补的中文译文没有过检查。
- 翻译只受 `chat.translate` 控制，连续失败单独熔断；同一会话的坐席发送在本实例内排队（最多等 10 秒，等不到的不译、照发）。坐席的话先译后落库（8 秒），译不成照发并标 `translationFailed`；给坐席的中文异步补，补上后 `translation_rev` 加一，坐席连接重推那一条（`ChatStreamHub.Source.updated`），同一 seq 会出现两次，客户端按 seq 覆盖。
- 调 AI 一律经 `ChatAiCalls`：不在事务里，超时不打断（打断会丢审计与花费），名额到真正结束才还，没排到名额的不计熔断；拿到名额后、调用前按用途复查开关。
- 任务：`chat.route`（10 秒）、`chat.summary`（15 秒）、`chat.mail`（20 秒）、`chat.retention`（每日，不开放手动；有商机的会话跳过，由 b2b 调 `ChatPrivacyApi`）。
- 权限 `chat:agent`（坐席）、`chat:manage`（敏感）；审计前缀 `chat:` 留存 1 年。开关 `chat.enabled`、`chat.ai`、`chat.translate` 默认关；参数 `chat.*` 在 V202612229460、V202612229481、V202612229502、V202612229503；列在 V202612229501，提示词登记在 V202612229500（正文 `src/main/resources/prompts/`，改了要升版本；`b2b-chat-reply` v2 在 V202612229513 登记，要求中文回答用全角标点，`ChatPrompts.REPLY_VERSION`，其余三个仍为 v1，变更 5-#795）。指标 `shop.chat.ai.*`，会话事件 `AI`（这一轮没正常回答的原因）、`AI_REVIEW`（复核拦下的稿：FLAGGED / NO_VERDICT，先于 `AI` 写），报表按它们统计；加原因要改 `ChatReportRepository`。告警日志 `CHAT_AI_DEGRADED`、`CHAT_AI_BUDGET_EXHAUSTED`、`CHAT_FOLLOWUP_OVERDUE`（后两条限频 10 分钟，与规则窗口一起改），运行手册 `docs/runbook/b2b-chat.md`。

## 依赖的模块
agent、notification、user 的 api 包；开关与参数经 common 的 `FeatureFlags` / `SysConfig`。

## 归属的表
`chat_visitor`、`chat_contact_lock`、`chat_session`、`chat_message`、`chat_event`、`chat_summary`、`chat_agent_presence`、`chat_setting`。

## 测试
评测用例 `src/test/resources/evals/`（app `ChatEvalTest` 用录制输出走整条路径，`ChatLiveEvalTest` 用真实模型、默认跳过；改提示词、规则、模型后都要跑，见运行手册）。AI：单测 `ChatReplyRulesTest`、`ChatReviewVerdictTest`、`ChatPiiScrubberTest`、`ChatLanguagesTest`，app `ChatAiIntegrationTest`（进程内 Claude 桩，桩可卡住验作废）、`ChatPiiGuardParityTest`。人工聊天：单测 `ChatRoutingPolicyTest`（路由全表与不变式）、`ChatStreamHubTest`、`ChatBusinessHoursTest`；app `ChatIntegrationTest`（真实 MySQL 与 Mailpit）、`B2bChatHttpIntegrationTest`（真实 HTTP 与 SSE）、`B2bChatRedisDownIntegrationTest`（Redis 停掉）、`B2bChatLinkIntegrationTest`（与询盘、商机、联系人的接线）、`ChatDeskHttpIntegrationTest`（坐席台：权限、审计、接起并发、上限、SSE 复核）。
