# 故障预案

依据：非功能与安全基线 §4（依赖降级）、§6（每条 P1 / P2 告警都要有 runbook）；交易状态机与钱货一致性专题（先锁货再退钱、先收钱再发货）。
告警规则的 `runbook_url` 指向本页各小节（`deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml`）。值班流程、升级与复盘见 [on-call 指南](oncall.md)，发布与回滚见 [上线 runbook](release.md)。

通用原则：

1. **先止血、后根因**。最快的止血是关闭对应功能开关（`feature_flag`，管理后台“系统设置 / 参数与功能开关” → 功能开关页签，system:config，预置角色“运维”可用；各实例最迟 30 秒生效；页面不可用时的兜底 SQL：`UPDATE feature_flag SET enabled = 0, version = version + 1, updated_at = UTC_TIMESTAMP(3) WHERE flag_key = '…'`）或回滚到上一版本（[release.md](release.md#回滚)）。
2. **钱货不变量优先**。任何手工修数都要满足“先锁货再退钱、先收钱再发货”；不直接改订单 / 支付 / 账本表，走管理后台的运营操作（强制关单、代取消、退款重试），留审计。
3. **不在日志、工单、聊天里贴个人信息**（邮箱、电话、地址、卡信息）。引用订单用订单号，引用买家用 accountId。
4. 命令中的 `{project}` 是 compose 项目名（dev = `shop`，staging = `shop-staging`）；AWS 阶段改用 ECS 控制台 / CloudWatch 的同名操作。

常用排查入口：

| 看什么 | 在哪里 |
| --- | --- |
| 交易健康、应用资源看板 | Grafana 文件夹 `shop`（dev `http://localhost:3001`，staging `http://localhost:13001`；只绑本机） |
| 某个请求的链路 | 错误体里的 `traceId` → Grafana Explore → Tempo |
| 日志 | Grafana Explore → Loki，`{service="web"} \| json \| level="ERROR"` |
| 打单失败、退款失败、对账差异等待办队列 | 管理后台：发货中心“打单失败”页签、售后“退款失败”、财务“税务补算 / 账本” |
| 事件发布登记 | `SELECT listener_id, COUNT(*), MIN(publication_date) FROM EVENT_PUBLICATION WHERE completion_date IS NULL GROUP BY listener_id;`（只读） |
| 定时任务最近成功 | 看板“定时任务心跳”表；`SELECT * FROM shedlock ORDER BY locked_at DESC;`（只读） |

---

## 全站不可用 / web 或 worker 全部不可用

告警：`shop-web-down`（P1）、`shop-worker-down`（P1）。

1. 确认范围：`curl -fs {买家站}/healthz`；`docker ps --filter name={project}-` 看 web / worker 是否在跑、是否反复重启（`RestartCount`）。
2. 容器退出或反复重启：`docker logs --tail=200 {project}-web-1`。常见原因：
   - OOM（exit 137，`docker inspect -f '{{.State.OOMKilled}}'`）→ 见 [内存与 OOM](#内存与-oom)；
   - 启动失败（缺配置、数据库连不上）→ 先看 [数据库故障](#数据库故障)；
   - 刚发布的版本有问题 → **直接回滚**（[release.md](release.md#回滚)），不在生产上排查。
3. 只有指标中断而服务正常（买家站能访问）：alloy 采集挂了，`docker restart {project}-alloy-1`；不是业务故障，降为 P3。
4. worker 全部不可用的影响：定时任务（超时关单、自动打单、退款兜底查询、对账巡检）与事件补投停止，**交易仍可下单**。恢复后任务按截止时间字段扫表补做（读时判定），事件发布登记由 worker 重启时补投，无需人工重放。

## 数据库故障

告警：`shop-db-redis-down`（P1，MySQL 或 Redis）、`shop-db-pool-pending`（P3）；OpenSearch 见[搜索降级](#搜索降级)。

| 依赖 | 影响 | 处置 |
| --- | --- | --- |
| MySQL | 全站写操作失败，readiness 失败、实例下线 | 看 RDS / 容器状态与磁盘；主从切换（RDS Multi-AZ 自动）后应用连接池自动重连。数据问题按 PITR 恢复到**临时实例**后人工修数，不覆盖生产库（RPO ≤ 5 分钟、RTO ≤ 2 小时） |
| Redis | 会话与结算会话失效（买家需重新登录、重新进入结算），付款失败计数与风控计数降级放行 | 生产一主一从自动切换；恢复后无需修数（缓存类读取已回源数据库） |
| 连接池排队 | 接口变慢，可能触发延迟告警 | 看“应用资源”看板的活跃连接与慢查询；临时可调 `DB_POOL_SIZE`（重启生效），根因多为慢查询或长事务；怀疑连接没归还时临时设 `DB_LEAK_DETECTION_MS`（毫秒，缺省 0 关闭，不小于 2000 且大于最长的正常事务，如 30000；重启生效），借出超时的连接会打 WARN 并带借出处堆栈，查完改回 0（压测记录 docs/perf/iteration-4.md） |

## 搜索降级

告警：`shop-opensearch-down`（P2，健康检查失败 3 分钟）、`shop-search-degraded`（P2，熔断打开或有搜索走降级，持续 5 分钟）。

影响：买家搜索与类目列表走 MySQL 简单查询（标题词前缀 + 类目，候选上限 200，没有分面、相关度和同义词，页面提示 “results may be incomplete”）；并发超过 8 个的降级查询和 MySQL 也失败时返回 503 SEARCH_UNAVAILABLE。联想词返回空，首页商品楼层不展示，下单、购物车、详情不受影响。

1. 管理后台“搜索运营”看 OpenSearch 状态、本实例熔断状态与强制降级开关（`search.force-degraded`，维护时可手动打开，用完关闭）。
2. 看 OpenSearch 容器 / 集群状态、磁盘与 JVM。熔断 1 分钟失败率 50% 打开，30 秒后半开试探，恢复后自动关闭，无需重启应用。
3. 恢复后核对：索引写入失败的事件由 worker 补投；数据有缺口时用管理后台“搜索索引 / 重建”或等每日重建（≤ 1 小时）；`suggest_term` 由 `search.suggest-sync` 每 5 分钟补齐（索引被清空时自动重建）。
4. 降级期间查询统计不计入（零结果不可信），零结果报表在这段时间会偏少。

## OpenSearch 磁盘水位与写入失败

告警：`shop-opensearch-disk`（P2，> 80%）、`shop-opensearch-write-blocked`（P2，有写入块）、`shop-search-index-write-failed`（P2，索引写入失败）。

影响：85% 不再分配新分片，90% 迁移分片，95%（洪水位）索引只读、建索引 403。查询不受影响，但搜索结果里的价格、库存、上下架会变旧；下单以交易侧校验为准，不受影响。这块盘通常也放 MySQL 与镜像，要当全站风险处理。

1. 看磁盘：`docker system df`、主机 `df -h`；管理后台“搜索运营”看 OpenSearch 状态。
2. 清磁盘：先清旧镜像（`scripts/lib/deploy-common.sh` 的清理逻辑保留最近的版本）、构建缓存（`docker builder prune`）；再看日志与备份目录。不要删 MySQL 数据卷。
3. 确认解除：降到高水位（90%）以下后 OpenSearch 会自动解除只读块，巡检指标 `shop_search_write_blocked` 回到 0。没有回到 0 时手动解除（生产先确认磁盘已降下来）：
   `curl -X PUT $OPENSEARCH_URL/item_v*/_settings -H 'Content-Type: application/json' -d '{"index.blocks.read_only_allow_delete": null}'`；建索引块：`curl -X PUT $OPENSEARCH_URL/_cluster/settings -H 'Content-Type: application/json' -d '{"persistent":{"cluster.blocks.create_index":null}}'`
4. 追平：写失败的事件留在事件发布登记里，worker 每分钟补投，`event_publication_incomplete` 回落即完成。积压过大或已超过一天时，用管理后台“搜索索引 / 重建”触发全量重建，或等每日重建。
5. 根因：磁盘容量不够就扩容；上云后托管 OpenSearch 看 FreeStorageSpace。

## 通知发送失败

告警：`shop-notification-send-failed`（P2），看 `shop_notification_send_failed_total` 的 reason；渠道持续不可用时先看到的通常是 `shop-event-backlog`。

- 事件驱动的邮件（订单确认、发货、退款等）：渠道临时故障时带退避重投（2、4、8、16、32、60、60 分钟，最多 8 次，实际首次重试受补投阈值影响约 5 分钟，合计约 3 小时）。
- 同步发送（新设备提醒、改邮箱通知、隐私回执、游客工单回执等）：地址与变量加密存 `notification_retry_payload`，任务 `notification.sync-send-retry` 每分钟按同一退避重发，到终态即删。普通邮件最多 8 次（约 3 小时），载荷存 6 小时；隐私回执（`PRIVACY_*`、`ACCOUNT_CLOSED`）优先，最多 28 次（约 23 小时），载荷存 26 小时。
- `retry_exhausted`：重试用尽或载荷过期都没发出，发送日志 FAILED / NOTIFY_RETRY_EXHAUSTED（载荷过期为 NOTIFY_RETRY_EXPIRED）。不会再发。按 `notification_send_log` 的 template_code、created_at 圈定受影响范围，由运营决定是否人工补发；隐私回执要优先处理（法定时限）。
- `sync_temporary`：只试一次的内容遇到临时故障：验证码（AUTH_OTP，过期就没有意义，买家重新获取，并提示改用 Google / Apple 登录）、弃购提醒（有自己的扫表任务）；以及数据密钥不可用、载荷存不进去时的兜底（日志 `retry payload not stored`），记 FAILED / CHANNEL_EMAIL_UNAVAILABLE。
- `stale_pending`：PENDING 超过 6 小时没动（发送途中进程退出），记 FAILED / NOTIFY_STALE_PENDING。

排查：
1. `shop_messaging_send_total{outcome}` 看 sent / rejected / error 的比例；日志搜 `notification send temporarily failed`，cause 里有 SMTP 返回码（454 限流、421 服务不可用、0 连接问题）。平台 SPI 计划 M1 起邮件经接入包 `messaging-smtp` 发出：先看健康检查 `spiPlugins`（或后台「平台配置 → 扩展与接入」）里它是否 ACTIVE——包被停用或加载失败时所有邮件都是临时故障（消息含 `UNSUPPORTED`），启用或修好后按重投自动补发；运行时日志 `SPI call …EmailPort#send provider=smtp … outcome=` 给出每次失败的分类。
2. 鉴权失败（包内 `MailAuthenticationException`，消息含 `AUTH_FAILED`）也按临时故障重投：修好凭证（`MAIL_USERNAME` / `MAIL_PASSWORD`，连接 `smtp-main`）后，窗口内的邮件会继续发。
3. 5xx 与地址错误是终态（CHANNEL_EMAIL_REJECTED），不重投。零星出现是地址问题；SES 账号被暂停（554）、发件人未验证时所有邮件都这样，由 `shop-messaging-rejected-rate` 告警，这段时间的邮件不会自动补发。
4. 渠道故障期间，每封待重投的邮件每分钟会有一条 `SimpleAsyncUncaughtExceptionHandler` 的 ERROR 日志（内容是 `notification not due for retry yet` 或临时故障），是预期噪声，随恢复消失。

## 短信验证码到达每日上限

告警：`shop-sms-daily-cap`（P2），看 `shop_sms_daily_cap_rejected_total`。只有中国站发短信（cn-#97）。

影响：当天剩余时间内注册、短信登录、找回密码发不出短信（`AUTH_SMS_UNAVAILABLE`）；密码登录与微信登录不受影响。次日（站点时区）自动恢复。

1. 判断是盗刷还是正常增长：只读查询 `otp_challenge` 当天 `channel = 'SMS'` 的条数，按 `ip`、`purpose`、小时看分布。少数 IP 段集中、验证通过的比例很低，是盗刷。
2. 盗刷：在后台风控黑名单封禁来源 IP，必要时下调 SEND_OTP 的风控阈值；**不要先调高上限**。
3. 正常增长：后台参数里调高 `user.sms.site-daily-limit`。短信按条计费，调高前算一下当天费用。

## 邮件额度与退信投诉

告警：`shop-mail-daily-volume-near-cap`（P2，最近 24 小时 `shop_messaging_send_total{channel="email",outcome="sent"}` 超过 `MAIL_DAILY_VOLUME_WARN`，缺省 80）、`shop-mail-bounce-rate`（P2，24 小时硬退信 ≥ 3 封且超过 3%）、`shop-mail-complaint-rate`（P2，24 小时投诉超过 0.1%）。

额度用满时（SES 沙箱每天 200 封、出沙箱后按账号配额；备用的 Resend 免费版每天 100 封）：接入包 `messaging-smtp` 把服务商的额度类拒绝（`quota`、`sending limit`、`rate exceeded`……，SES 的 554 也算）按临时故障处理，不当成地址问题：
- 事件驱动的邮件按“通知发送失败”的退避重投，次日额度恢复后补发。
- 验证码（AUTH_OTP）只试一次：发不出时买家看到发送失败、可改用 Google / Apple 登录，同时 `shop-notification-send-failed` 告警（reason `sync_temporary`）。不会静默丢弃。

处理：
1. 先确认是正常增长还是异常：`notification_send_log` 当天按 template_code、小时看分布；验证码集中在少数 IP 时按盗刷处理（风控黑名单、调低 SEND_OTP 阈值）。
2. 正常增长：在 SES 控制台申请提高配额（Account dashboard → Request a sending quota increase），批下来后按 `docs/runbook/mail-provider.md` 第 1 节的规则调 `MAIL_DAILY_VOLUME_WARN` 并重建 lgtm；SES 不可用时的备用见 `docs/runbook/mail-provider.md` 第 5 节。
3. 告警邮件本身走 Grafana 的 `GF_SMTP_*`：生产不要和零售邮件共用同一个有每日上限的账号，或把 `ALERT_RECEIVER` 设为 webhook。

退信与投诉：SES 的回调 `/webhooks/messaging/ses/ses-main`（备用的 Resend 为 `/webhooks/messaging/resend/resend-main`，未启用）把硬退信与投诉地址写进抑制名单（`suppression_list`，范围 ALL），之后不再给这些地址发邮件。比例偏高时：
1. 看 `shop_messaging_feedback_total` 的 provider、type；日志搜 `mail feedback published`（只有事件号与条数，没有地址）。
2. 硬退信多：通常是注册时填错邮箱或导入了旧名单；营销邮件先暂停（后台功能开关），查来源。
3. 投诉多：检查营销邮件是否只发给订阅了的买家、退订链接是否可用；SES 的投诉率超过 0.5% 可能暂停整个账号的发信。
4. `type="invalid"` 持续出现是验签失败（密钥不对或有人伪造），看“webhook 验签失败”。

## 下单与支付链路 5xx

告警：`shop-checkout-5xx`（P1，结算 / 提交 / 支付确认 5 分钟 5xx > 5%）、`shop-api-5xx`（P2，全部接口 > 2%）。

1. 看板“错误最多的接口”定位 uri；Loki 按 `level="ERROR"` 找异常，取 traceId 看链路。
2. 刚发布 → 回滚。依赖故障 → 转对应小节（支付渠道、税务、数据库）。
3. 提交订单失败但未扣款：买家重试即可（提交幂等，submitToken）；**不要**手工补单。
4. 恢复后核对：`trade_order` 中 5xx 期间的待付款单由超时关单任务按 `pay_deadline` 正常关闭；钱货巡检次日会报告异常组合。

## 渠道熔断打开

告警 shop-channel-breaker-payment（P1）、shop-channel-breaker-degraded（P2），指标 `shop_channel_breaker_state{channel}`（支付在平台 SPI 计划 M5 之后：`stripe` / `paypal` 是接入包路径的运行时熔断，读配置 `shop.channel.breaker.stripe|paypal.*`；旧实现的 `stripe-legacy` / `paypal-legacy` 已随 MC 删除）（0 关闭、1 半开、2 打开）、`shop_channel_breaker_rejected_total{channel}`（被挡下的请求）。状态在进程内，web 与 worker 各自判断，按实例看。默认 1 分钟失败率 50%（至少 10 次）打开，30 秒后半开试探 3 次，配置 `shop.channel.breaker.*`。

打开时发生什么：

| 渠道 | 被挡下的调用 | 用户或系统看到什么 | 不受影响 |
| --- | --- | --- | --- |
| stripe / paypal | 建单、取支付方式、确认、退款、建钱包订单 | 买家：PAY_CHANNEL_UNAVAILABLE（“支付暂不可用”），尝试不进入处理中，可直接重试；退款：进退避重发（同一 attemptNo） | webhook 入站、查询类补偿任务、对账、拒付操作 |
| octopus（AI 模型，shop-channel-breaker-ai，P2；参数 `shop.channel.breaker.octopus.*`） | 同步补全、批量提交 / 查询 / 取结果 | AI 网关记 FAILED 并返回 AGT_AI_UNAVAILABLE：聊天转人工，离线任务进重试 | 不调模型的功能 |
| stripe-tax | 计算、提交、冲回（运行时按契约方法声明，平台 SPI 计划 M4） | 计价走备用税率（estimated，平台承担差额，之后补算）；提交与冲回事件保持未完成，自动补投 | 读交易行 |
| easypost | 询价、买面单（运行时按契约方法声明，平台 SPI 计划 M3） | 打单记 PROVIDER_ERROR，进重试与“打单失败”待办；结算运费不受影响（运费模板） | webhook 入站、查已购、轨迹、作废、交接 |
| easypost-address | 地址校验（同上，熔断分组 address） | 跳过校验并提示买家核对，打单时承运商再校验 | — |

处置：

1. 先看是渠道还是我们：渠道状态页（status.stripe.com、paypal-status.com、easypost 状态页）；`shop_payment_channel_errors_total{kind}` 区分 auth（查密钥，见“支付渠道故障”）、rate_limited、unavailable。
2. 渠道恢复后熔断自动半开、关闭，一般不用操作。确认 `shop_channel_breaker_state` 回到 0，`/admin` 待办里打单失败与退款异常在消退。
3. **确实要绕过**（误判、只有一个实例卡住）：设 `CHANNEL_BREAKER_ENABLED=false` 重新部署（全部渠道），或 `JAVA_EXTRA_OPTS=-Dshop.channel.breaker.stripe.enabled=false`（单个渠道，名字见上表）。超时仍然存在，不会造成重复扣款（幂等键不变）。
4. 故障超过 5 小时：退款超过自动重发上限转退款异常，按“退款异常”处理；告警 shop-refund-exception 会触发。

结果未知的付款与退款不因熔断改变：超时只累计失败，幂等键与兜底查询照旧，不会当作失败释放库存或额度。

## 支付渠道故障

告警：`shop-payment-success-drop`（P1，技术口径支付成功率 15 分钟 < 95%）、`shop-checkout-5xx`、`shop-payment-channel-auth`（P1，渠道鉴权 / 权限失败）、`shop-payment-backfill-truncated`（P2，事件补拉截断）。

1. 区分买家原因与渠道原因：看板“支付结果（按原因）”，`class="technical"` 的 `CHANNEL_ERROR` / `UNKNOWN` 激增才是渠道问题；`CARD_DECLINED`、`RISK_BLOCKED` 激增是风控 / 欺诈问题（见 [拒付激增](#拒付激增)）。
2. 确认 Stripe 状态：Stripe Status 页面；Stripe Dashboard → Developers → Logs / Webhooks（失败的 webhook 投递）。
3. 设计降级：支付不可降级，结算页提示“支付暂不可用”；Stripe 熔断打开期间不要反复重试。
4. 渠道恢复后：
   - 处理中的支付尝试由 `payment.pending-txn-query`（每分钟）主动查询推进；
   - 漏掉的 webhook 由 `payment.event-backfill`（每小时）补拉最近 2 小时事件，`payment.channel-event-retry` 重试失败事件；超过 2 小时的中断，在管理后台按父单号查询支付结果或联系后端手动触发补拉；
   - 超时关单与到账竞态由支付侧自动处理（关单后到账自动全额退款 PAID_AFTER_CLOSED）。
5. PayPal 加入后可切换渠道（一期只有 Stripe）。
6. 鉴权失败（`shop_payment_channel_errors_total{kind="auth"}`，日志 “stripe authentication / permission failed”）：API Key 失效、轮换后未重启生效或受限 Key 缺权限。核对 secrets 中 `STRIPE_API_KEY` 与 Stripe Dashboard → Developers → API keys，修复后重启 web 与 worker。期间的退款保持处理中按退避自动重发（最多约 5 小时，超限进入[退款异常](#退款异常成功后又失败--重发超限--渠道已退)），支付尝试由兜底查询推进，无需手工补单。限流（`kind="rate_limited"`）同样按退避重发，持续出现时检查是否有任务异常放大请求量。
7. 补拉截断（日志 “stripe event backfill truncated”）：Stripe 事件列表按时间倒序，截断丢的是窗口里最早的事件。到 Stripe Dashboard → Developers → Events 按时间核对，对缺失的事件在 Webhooks 页面“重新发送”，或在中断结束后缩小窗口手动触发补拉；同时查明事件量暴增原因（异常重试、攻击、批量操作）。

## 支付接入包异常（原「支付切回旧实现」）

平台 SPI 计划 MC（2026-11-21）：支付只有接入包（`payment-stripe`、`payment-paypal`）一条路径，旧的进程内实现（模块 channel-payment-legacy）与切换开关 `spi.cutover.payment` 已删除，**没有一键切回**。开关行保留为 1 且标「已停用」（迁移 `V202612229406`），代码不再读它；不要把它改成 0——回退到 MC 之前的镜像时，旧代码会按 0 走旧实现。

什么时候按本节处理：部署后支付成功率下降、`shop.spi.calls{spi="PaymentProvider", outcome!="success"}` 或 `shop_payment_channel_errors_total` 突增、`spiPlugins` 健康项里支付包不是 ACTIVE、webhook 验签失败突增，而渠道状态页正常。

1. 先按[渠道熔断打开](#渠道熔断打开)与上面的支付渠道各项排查（凭证、base-url、连接配置 `shop.biz.connections.stripe-vsmall|paypal-vsmall`）。
2. 是代码问题时：上线前用回退 PR 或热修（与 M1–M4 一致，用户决定 2026-11-21）；回退到 MC 之前的提交时，开关行仍为 1，所以仍走接入包，回退本身不会切到旧实现。
3. 在途的支付与退款不用处理：处理中的尝试由 `payment.pending-txn-query` 推进，退款按 attemptNo 重发由渠道去重；webhook 收件箱按 (provider, 事件号) 去重，不会重复发布。
4. 修复后跑 `scripts/demo/e2e/payment_flows.py --fast-label --only L02 --only L03` 核对。

不能用的办法：停用支付包（R6）不是回退——支付没有平台默认实现，停用包即渠道不可用。

## 税务降级

告警：`shop-tax-fallback`（P2，Stripe Tax 开启时出现按备用税率估算）。

1. 影响：不拒单，订单打标 `tax_estimated`，按州基础税率估算；差额由平台承担，不向买家补收（非功能与安全基线 §4）。
2. 确认 Stripe Tax 可用性（Stripe 状态页、`channel-tax` 日志 `stripe tax ... fall back`、`SPI call ... provider=stripe-tax package=tax-stripe outcome=…`；管理后台「平台配置 → 扩展与接入」看 `tax-stripe` 包是否 ACTIVE、近一小时失败数）。持续不可用且噪声大时可暂时关闭开关 `tax.stripe`（明确降级，告警停止；`stripe_enabled="false"` 不告警）。
   - 怀疑接入包本身有问题（加载失败、版本异常）时，也可以在「扩展与接入」停用 `tax-stripe` 包：计价照样按备用税率收单（平台默认实现），提交与冲回事件保持未完成、启用后自动补投；停用期间仍记 `stripe_enabled="true"`，告警不会停。税没有旧实现可切回（平台 SPI 计划 M4 不保留旧实现），回退只能是这两种降级或回退代码。
3. 恢复后：`trade.tax-recalc`（每小时第 23 分）对估算子单重新计算并提交税务交易；在管理后台“财务 / 税务补算”核对差异合计，月末与财务对账。
4. 备用税率表（`tax.fallback.state-rates`）的维护责任人：财务；调整后 30 秒生效。

## 政策页回退静态内容

告警：`shop-policy-static-fallback`（P2，10 分钟内买家站政策页取不到 CMS 生效版本、显示迁移时的静态文本；变更 iteration-5 #522、#768）。来源是 buyer-web 的 stderr 日志 `policy page fallback: slug=…, reason=unavailable | invalid-template`（Loki 查询 `{service="buyer-web"} |= "policy page fallback"`）。

1. 影响：页面能打开，但条款是迁移时的版本。CMS 发过新版（如配送政策第 2 版）后，买家看到的可能是旧条款，属法律风险，当天处理。
2. 按 `reason` 分：`unavailable` = 后端失败、没有生效版本或响应缺字段，查 web 是否健康、`/api/buyer/v1/policies/{slug}` 是否 200、管理后台“内容 / 政策页”该页有没有生效版本；`invalid-template` = 生效版本的模板或生效时间不合法（日志带 version），在后台修正后重新发布。
3. 恢复后：买家站缓存 60 秒内失效（发布即失效会更快，见 `shop_buyer_revalidate_total`），打开对应政策页核对版本号。

## EasyPost 故障

告警：`shop-label-failure-rate`（P2，1 小时打单失败率 > 10%）。

1. 发货中心“打单失败”页签看失败原因分布：
   - `PROVIDER_ERROR` / 余额不足：EasyPost 故障或面单钱包余额不足 → 查 EasyPost 状态页与账户余额；自动打单按 5 / 15 分钟退避最多 3 次，之后转人工队列；
   - `ADDRESS_INVALID`、缺重量、无箱规、无可用服务：数据问题，按单处理（联系买家改地址、补商品重量 / 箱规）。
2. 结算运费不依赖 EasyPost（运费模板计算），故障期间可正常下单；发货时效受影响时注意 FTC 发货期限（`fulfillment.ship-overdue` 会在截止前 24 小时告警并按规则发延迟通知）。
3. 恢复后在发货中心批量重新打单；轨迹 webhook 中断期间由 `fulfillment.tracking-poll`（每 6 小时）补拉。
4. 平台 SPI 计划 M3 起 EasyPost 请求由接入包 `logistics-easypost` 发出：`/actuator/health` 的 `spiPlugins` 与后台「扩展与接入」看包是否 ACTIVE（非关键包，加载失败时应用照常启动，但打单全部 PROVIDER_ERROR）。没有旧实现可切回；怀疑包本身有问题时只能回退代码，在「扩展与接入」停用 `logistics-easypost` 包等于让打单与地址校验全部走降级（打单进重试与待办、地址校验跳过），不是修复。

## 事件积压

告警：`shop-event-backlog`（P2，最早未完成事件等待 > 15 分钟）。

1. 只读查询积压分布（见上表“事件发布登记”），定位是哪个监听器（`listener_id`）。
2. 常见原因：监听器持续抛异常（看 Loki 中该监听器类名的 ERROR）、下游依赖不可用（OpenSearch、SES）、worker 不在（先看 [worker 不可用](#全站不可用--web-或-worker-全部不可用)）。
3. `events.resubmit-incomplete` 每分钟补投超过 5 分钟未完成的事件，监听器按 eventId 幂等（ConsumedEventGuard）；修复根因（或回滚）后积压会自动消化，**不要手工删除** EVENT_PUBLICATION 记录。
4. 积压超过 1 小时且涉及资金（支付、退款、结算凭证）时升级为 P1，修复后核对当日账本借贷平衡与钱货巡检。

## 事件被放弃（死信）

指标 `event_publication_dead` > 0（P2，变更 iteration-5 #822）；worker 日志里有 ERROR `gave up N event publication(s) …`（带监听器 id、事件类型与条数，不带事件正文）。

补投任务 `events.resubmit-incomplete` 每轮先把未完成且已补投 `shop.events.resubmit-give-up-attempts`（`EVENT_RESUBMIT_GIVE_UP_ATTEMPTS`，缺省 30，按退避约一天多；0 = 不放弃）次的登记从 `EVENT_PUBLICATION` 移到 `event_publication_dead`，之后**不再自动重试**。

1. 管理后台“系统设置 / 定时任务 / 事件死信”（权限 `system:job`）看是哪个监听器、哪类事件、什么时候被放弃的。页面与接口都不显示事件正文；确需看正文时由有库权限的人只读查询 `event_publication_dead.serialized_event`，不要贴到工单或聊天里（可能含个人信息）。
2. 按监听器类名在 Loki 查 ERROR，修复根因（代码缺陷发版、下游恢复、数据修正）。根因没修就重投只会再失败一天后又回到死信。
3. 修复后在页面逐条点“重投”：登记放回 `EVENT_PUBLICATION`（尝试次数清零），补投任务下一分钟投出；监听器按 eventId 幂等，重复投递不会重复处理。重投记审计 `system:job:event-requeue`。死信行保留作痕迹（状态“已重投”、重投次数 + 1），7 天后随每日清理删除；重投后又失败到上限会再次回到“待处理”。
4. 确认不需要再处理的（例如业务上已人工补偿）：留在死信表里不重投即可，但指标会一直 > 0；要消掉告警由有库权限的人删除该行并在工单里记录原因。**不要手工往 `EVENT_PUBLICATION` 插记录**。
5. 涉及资金的事件（支付、退款、结算凭证）被放弃时升级为 P1，重投完成后核对当日账本借贷平衡与钱货巡检。

## 定时任务心跳缺失

告警：`shop-job-heartbeat`（P2，任务超过 3 个周期没有成功；周期由 worker 启动时按 `@Scheduled` 登记）。

1. 告警标签 `job` = 调度锁名，对照专题“超时与定时任务”的任务表看职责。
2. 看 worker 日志中该任务的异常；`SELECT * FROM shedlock WHERE name = '{job}'`，`lock_until` 远在未来说明上次执行卡住（锁最长持有时间到期后自动释放）。
3. 任务都按业务表的截止时间字段扫表、读时判定：恢复后下一轮会补做，不需要手工补跑。需要立即补做的（如超时关单）可重启 worker 触发。
4. 每日任务（洛杉矶时间）刚部署后 3 天内不会误报：未成功过的任务按本进程开始跟踪的时间计。

## 定时任务逐条失败

告警：`shop-job-items-failed`（P2，`job_items_failed_total{job}` 最近 1 小时增加）。扫表任务逐条容错，单条失败不中断本批；一轮全部失败时还会抛 `JobItemsFailedException`，心跳不更新，`job_status` 记 FAILED（累计 3 个周期触发心跳告警）。

1. 告警标签 `job` = 调度锁名。worker 日志里按任务对应的 `failed` 日志查具体单号（aftersale.compensate 是退款发不出去，优先处理）。
2. 只有个别单号反复失败：是坏数据，按单号查原因修复；其余单不受影响。
3. 大面积失败：先看依赖（数据库、Stripe、EasyPost、SMTP）；恢复后下一轮自动补做，不需要手工补跑。

## 对账与巡检差异

告警：`shop-consistency-diff`（钱货禁止组合巡检，`trade_consistency_open` / `report_consistency_open`）、`shop-reconcile-diff`（金额一致性巡检 `report_amount_check_open`、每日对账汇总 `report_recon_total_diffs`）、`shop-payment-reconcile-diff`（支付渠道日对账 `shop_payment_reconcile_open_diffs{provider}`），均 P2。

1. 管理后台查看差异明细（巡检结果表按组合号与订单号）；每条差异须人工确认处置并记录。
2. 按“交易状态机与钱货一致性”专题对应组合的处置说明修复：典型如“已退款未拦截”→ 拦截或追回；“已发货未收款”→ 核对支付记录与渠道。
3. 修数一律经管理后台运营操作（留审计），不直接改表；处置后次日巡检应清零。
4. 上线首月每天早晚各看一次（非功能与安全基线 §6）。
5. 支付渠道日对账差异在管理后台“渠道对账”处理：CHANNEL_ONLY（渠道有、本地没有）先查是否漏处理 webhook，或有别的系统共用同一渠道账号；LOCAL_ONLY（本地有、渠道没有）核对渠道后台。处置须另一人复核，提交后告警即恢复。

## 供应商余额与资金对账

告警：`shop-supply-wallet-low`（P2，`shop_supply_wallet_days_left` < 3，即余额低于近 7 天日均采购扣款 × 3）、`shop-supply-recon-diff`（P2，`shop_supply_recon_open_diffs` > 0，余额流水对账差异次日复核仍不平）。平台 SPI S9，开关 `supply.wallet-recon`。

1. 余额低：财务在 CJ 后台充值（预充值；充值到账后下一次 `supply.wallet-statement` 同步到 RECHARGE 流水，账本记借 SUPPLIER_PREPAID 贷 PLATFORM_BANK）。余额不足时采购单停在「待充值」，充值后自动续付；工作台「供应商余额低于水位」与工单 WALLET_LOW 在余额恢复后的下一小时自动关闭。
2. 对账差异：管理后台「供应链 → 资金对账」（`supply:finance`）。PO_UNPAID（采购单没有扣款流水）先查采购单是否其实未付或供应商延迟出账；AMOUNT_MISMATCH 核对 CJ 订单金额（运费、优惠）；CLAIM_UNREFUNDED 联系供应商催款；WALLET_ONLY 是在供应商后台手工下的单或手工调整，确认来源后标记已解决或忽略（说明必填，记审计 `supply:recon:resolve`）。
3. 连续 7 天无扣款会开 WALLET_IDLE：CJ 账号 30 天无交易会被停用，预发账号每月下一笔小额交易。
4. 余额流水字段（`wallet/billingHistory`）按 cj-mock 约定实现，**待 CJ 沙箱账号到位后核对**。

## 退款失败

告警：`shop-refund-failed`（P2，30 分钟内有退款失败）。

1. 售后“退款失败”列表与支付退款单状态：`permanent=true` 为渠道明确拒绝（如原卡已销户、超过可退期限），`false` 为可重试（网络、渠道 5xx）。
2. 可重试的由 `payment.pending-refund-query` 与 `aftersale.compensate` 自动补偿；永久失败的在售后详情“退款失败重试”或转线下退款（记录线下凭证）。
3. 退款失败不影响已拦截的货（先锁货再退钱）；超过 3 个工作日未退成须联系买家说明。

## 退款异常（成功后又失败 / 重发超限 / 渠道已退）

告警：`shop-refund-exception`（P2，1 小时内新增退款异常待办，标签 `type`）。系统对以下三类退款**不自动处理**，统一进入管理后台“资金与风控 · 退款异常”（权限点 `payment:refund:exception`，预置财务角色已授予），处理须填核对备注，记审计 `payment:refund-exception:resolve`。

| 类型 | 含义 | 钱的状态 | 处理 |
| --- | --- | --- | --- |
| FAILED_AFTER_SUCCEEDED（成功后又失败） | Stripe 先报退款 succeeded，后又报 failed（常见：卡已注销、发卡行退回） | 本地已记退款成功、已发 RefundSucceeded、账本已记 REFUND，但款没到买家 | 不自动冲回账本（需财务口径）：财务联系买家，线下重新退款（或原卡外的方式）并按财务流程冲账，处理后点“已知悉” |
| RETRY_EXHAUSTED（重发超限） | 渠道持续不可用 / 限流 / 鉴权失败，按 1、2、4 … 分钟（单次最长 1 小时）退避自动重发 10 次仍未成功 | 退款单处理中，可退额度仍被占用（请求可能已到达渠道，不能释放） | 先在 Stripe Dashboard → Payments 按退款单号（metadata.refund_no）核对：未退且渠道已恢复 → “重新提交”（同一幂等键，24 小时内不会重复退款；超过 24 小时须先确认渠道确无此退款）；渠道已退 → “标记已退款”；渠道明确失败 → “标记退款失败”（释放额度，售后可再发起） |
| CHANNEL_ALREADY_REFUNDED（渠道已全额退款） | 退款请求被 Stripe 以 charge_already_refunded 拒绝 | 退款单处理中、额度未释放（防止再退一次） | 在 Stripe 后台核对这笔扣款的退款记录：确为本单应退的钱（如先前尝试已成功、或客服在 Stripe 后台手工退过）→ “标记已退款”（记 REFUND 流水、发 RefundSucceeded）；否则 → “标记退款失败”并查明谁在渠道侧退了款 |

1. 渠道结果晚到（webhook / 兜底查询）时，“重发超限”“渠道已退”两类待办自动关闭（处理结果显示“渠道结果到达自动关闭”）；“成功后又失败”必须人工确认。
2. 同一退款单同一类型只登记一次（webhook 重放、补拉不会重复告警）；告警按 1 小时增量触发，未处理的待办以后台列表为准，每日早晚各看一次。
3. 标记成功 / 失败与渠道回执走同一推进逻辑，售后、交易随 RefundSucceeded / RefundFailed 自动联动，不要直接改表。

## webhook 验签失败

告警：`shop-webhook-signature`（P2，某个 `/webhooks/*` 10 分钟内 400 / 401 占比 > 10%）。

1. 刚轮换过密钥：确认 secrets 中 `STRIPE_WEBHOOK_SECRET` / `EASYPOST_WEBHOOK_SECRET` / `SUPPORT_TOOL_STUB_SECRET` 与渠道侧一致，重启 web 生效。
2. 时间戳过期（Stripe 容差 300 秒）：检查主机时钟同步。
3. 来源不明的大量失败：可能是探测或重放攻击，验签失败的请求不会落库；必要时在 WAF / 网关按来源限流。
4. 修复期间漏掉的真实事件由补拉任务（Stripe event-backfill、EasyPost tracking-poll）补齐。

## 延迟 SLO 不达标

告警：`shop-latency-pdp` / `-cart` / `-checkout` / `-submit`（P2，超过 SLO 阈值的请求占比 > 5%，即 p95 不达标）。

1. 看板 p95 与“应用资源”：CPU、GC、连接池排队、依赖延迟（Tempo 链路中最慢的 span）。
2. 常见：慢查询（缺索引）、外部依赖变慢（Stripe Tax 3 秒超时会拖慢结算）、实例数不足（AWS 阶段按 CPU 60% 自动扩容）。
3. 当月错误预算消耗超过 50% 时，发布前须在 staging 做主链路回归；耗尽时暂停非修复类发布（非功能与安全基线 §3）。

## 内存与 OOM

告警：`shop-jvm-heap`（P2，堆使用率 > 90% 持续 10 分钟）、`shop-restart-loop`（P2，30 分钟内重启 ≥ 2 次）。

1. `docker inspect -f '{{.State.OOMKilled}} {{.RestartCount}}' {project}-web-1`；ECS 看停止原因 `OutOfMemoryError: Container killed`。
2. 堆持续高位：可能内存泄漏或大查询（导出、报表）。先扩容止血（容器上限 `WEB_MEM_LIMIT` / `WORKER_MEM_LIMIT`，JVM 堆 ≈ 上限 × MaxRAMPercentage 55%），再取堆转储分析（`jcmd 1 GC.heap_dump`，转储含个人信息，只在受控主机分析，用后删除）。
3. 容器 OOM 但堆不高：非堆（元空间、线程栈、直接内存）超限，调低 MaxRAMPercentage 或调高容器上限。
4. 本机 Docker 部署时注意整台虚拟机内存（dev + staging 共用 12GB），见 docs/runbook/self-hosted-runner.md。

## 主机资源与备份

告警：`shop-host-disk`（P2）、`shop-host-disk-critical`（P1）、`shop-host-memory`（P2）、`shop-redis-memory`（P2）、`shop-backup-full-stale`（P2）、`shop-backup-binlog-stale`（P2）。
单机部署时 MySQL、binlog、本地备份、日志、镜像共用一块盘，磁盘写满会让 MySQL 停止写入、全站下单失败。

1. 磁盘：`df -h /`；`sudo du -xh --max-depth=1 /var/lib/docker /var/backups | sort -h | tail`。常见占用与处置：
   - 旧镜像：`docker image prune -a --filter until=168h`（部署脚本平时会清，回滚需要的上一版本保留）；
   - 本地备份：`BACKUP_RETENTION_DAYS` 调小（异地副本还在）；binlog 保留期 `MYSQL_BINLOG_EXPIRE_SECONDS` 须 ≥ 备份保留天数 + 1 天；
   - 观测数据：lgtm 数据卷按保留期自动删（[alerting.md](alerting.md#主机与-redis-指标)），仍偏大时调小 `PROMETHEUS_RETENTION_SIZE`；
   - 仍不够：EBS 在线扩容（控制台改卷大小 → `sudo growpart` + `resize2fs`，不停机）。
2. 内存：`docker stats --no-stream` 看哪个容器涨；单个 JVM 见[内存与 OOM](#内存与-oom)。蓝绿排空期两色并存会多约 3 GB，排空结束（15 分钟）后应回落。
3. Redis：`docker exec {project}-redis-1 redis-cli info memory`、`info stats` 的 `evicted_keys`。到顶后按 volatile-lru 先淘汰会话与结算会话（买家被登出、重新结算），
   不带过期的键写入报 OOM。短期可调高 `REDIS_MAXMEMORY` 与 `REDIS_MEM_LIMIT`（Redis 容器重建，RDB 快照保留会话）；查是谁在写大量键。
4. 备份：`crontab -l` 是否有 `mysql-backup.sh full` 与 `binlog` 两行；手动跑一次 `scripts/ops/mysql-backup.sh full --env prod` 看报错。
   上传失败（退出码 1）多为实例角色或桶策略问题，本地副本仍在；修好后再跑一次，指标更新即恢复。

## 拒付激增

告警：`shop-dispute-surge`（P2，24 小时拒付率 > 0.75% 且 ≥ 3 笔，或 24 小时 ≥ 10 笔）、`shop-dispute-rate-critical`（P1，> 0.9% 且 ≥ 5 笔）。指标 `shop_disputes_opened_total{reason}`、`shop_disputes_closed_total{outcome}`、`shop_early_fraud_warnings_total`（应用领域事件计数，见 [alerting](alerting.md#指标清单应用侧)）。

1. 看规模与集中度：Grafana Explore 查 `sum by (reason) (increase(shop_disputes_opened_total[24h]))`——`fraudulent` 为主是盗卡 / 欺诈，`product_not_received` / `product_unacceptable` 为主是履约或商品问题；再看同期 `shop_early_fraud_warnings_total`。Stripe Dashboard → Disputes 与 Radar 看是否集中在某些商品、地址、IP、卡 BIN；管理后台“支付与退款 · 拒付”按举证截止排序。
2. 止血（欺诈类）：
   - 有拒付 / 欺诈预警历史的账号已自动提高付款风险分（用户模块，参考 Stripe Radar），必要时在“风控 / 黑名单”加 ACCOUNT / CARD / ADDRESS / IP；
   - 收紧付款风控（运行参数 `velocity.CONFIRM_PAYMENT`、`risk.chargeback.*` 权重与阈值）；
   - 高风险商品临时下架或限购；必要时用功能开关暂停新客下单。
3. 止血（履约 / 商品类）：查对应商品与承运商的签收证明、物流异常与客服工单，修正详情页描述或发货流程；与客服确认是否有批量未送达。
4. 已发生的拒付：交易 DISPUTE 暂停、履约拦截未出库的发货单（系统自动）。在举证截止前提交证据：拒付详情页“生成证据草稿”自动汇总订单与行、收货地址、物流轨迹与签收证明、客服工单摘要与退款政策链接，运营核对后提交；截止前 3 天系统再发运营提醒邮件。败诉 / 接受后：整笔扣回且未出库的子单由系统取消（拦截发货、库存回可售、关单、冲合同负债），已出库的留在“拒付暂停”队列人工处理；税务冲回与结算冲正由系统处理，财务月末核对。
5. 拒付率超过 0.9%（P1）：通知负责人与财务，准备向 Stripe 说明整改措施；连续两个月超过卡组织阈值会进入监控计划（罚金、可能停止收单）。
6. 恢复判断：24 小时拒付率回到 0.75% 以下且无新增集中来源；在本节记录处置过程与原因。

## 回滚

发布后出现 P1 / P2 且与本次发布相关时，**先回滚再排查**。步骤、N−1 兼容性与演练记录见 [上线 runbook](release.md#回滚)。数据问题按 PITR 恢复到临时实例后人工修数，不直接覆盖生产库。
