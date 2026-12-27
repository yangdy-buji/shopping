# 告警与看板

依据：非功能与安全基线 §3（SLO）、§5（可观测性、worker 心跳）、§6（分级）；迭代 4 用户决定 #1（环境无关、在 staging 做实）、#2（先接通用 webhook）；用户决定（2026-11-02）告警渠道使用邮箱 alert@voyageseekllc.com。

## 组成

| 部分 | 文件 | 说明 |
| --- | --- | --- |
| 指标 | 应用 `/actuator/prometheus`（管理端口 8081） | Micrometer：HTTP（按 SLO 阈值分桶）、JVM、Hikari、任务心跳、事件积压、依赖健康、业务计数。OTel 代理只导出链路（`OTEL_METRICS_EXPORTER=none`） |
| 采集 | `deploy/docker/alloy/config.alloy` | alloy 发现本 compose 项目（`SHOP_COMPOSE_PROJECT`，含蓝绿发布的 `-blue` / `-green` 颜色项目）的 web / worker 容器，每 15 秒抓取，remote write 到 lgtm 内的 Prometheus；`job` = web / worker |
| 告警规则 | `deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml` | Grafana 统一告警，46 条，PromQL（`shop-policy-static-fallback` 与 B2B 站点、聊天 AI / 待处理的几条为 LogQL）；随 otel-lgtm 启动加载（文件夹 `shop`，界面上不可编辑，改规则走合并请求） |
| 联系点与通知策略 | `deploy/docker/grafana/provisioning/alerting/shop-contact-points.yaml` | `shop-email`（邮件，默认）、`shop-email-webhook`（邮件 + webhook，配置了 webhook 时）、`shop-webhook`（只 webhook）；按 severity 分路由与重复间隔；旧联系点 `shop-mailpit` 由 provisioning 删除 |
| 看板 | `deploy/docker/grafana/dashboards/*.json` | `shop / 交易健康`（业务漏斗、下单与支付、错误率、p95、事件与任务心跳）、`shop / 应用资源`（依赖健康、JVM、CPU、连接池、重启） |

规则与看板只用 PromQL 和应用自带指标，不绑定运行环境：AWS 阶段可原样用于 Amazon Managed Prometheus / Grafana（ADOT 的 prometheus receiver 抓同一端点），或按同样的表达式改写为 CloudWatch 告警（设计原写 CloudWatch → SNS，见设计变更 iteration-4 #60）。

## 启用（dev / staging）

可观测性栈随 `OBS=1` 部署启动：

```bash
OBS=1 scripts/deploy-dev-local.sh                       # dev：Grafana http://localhost:3001
OBS=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh    # staging：Grafana http://localhost:13001（deploy/env/staging.env 的 GRAFANA_PORT）
```

内存：lgtm 上限 1 GiB（`LGTM_MEM_LIMIT`）、alloy 256 MiB；dev 与 staging 同时开启约多占 2.5 GiB，本机 12 GB 上按需开启（staging 做实时优先 staging）。

生产（`shop-prod`）始终启动可观测性，Grafana 只绑 `127.0.0.1:23001`（经 SSH 隧道访问），见 [prod-docker.md](prod-docker.md)。

### 联系点与邮件

告警邮件收件人 `ALERT_EMAIL_TO`，prod / staging / dev 默认都是 `alert@voyageseekllc.com`（用户决定 2026-11-02；env 或 secrets 文件可覆盖）。是否真正外发取决于 Grafana SMTP 是否配置：

| 环境 | SMTP 未配置 | SMTP 已配置（secrets 文件 `GF_SMTP_*`） |
| --- | --- | --- |
| dev | 投递到本环境 Mailpit（`http://localhost:8025`），不外发 | 不配置（dev 告警噪声大），保持 Mailpit |
| staging | 投递到 staging Mailpit（`http://localhost:18025`），不外发 | 外发到 `alert@voyageseekllc.com`（协调人已写入 runner 机器的 staging.secrets，2026-11-02） |
| prod | 生产不启动 Mailpit，**告警邮件无法投递**；`deploy-prod.sh` 输出醒目警告（不阻断部署） | 外发到 `alert@voyageseekllc.com`（prod.secrets 已写入，2026-11-02） |

secrets 文件（`~/.config/yuanyuan/{env}.secrets`，600，仓库外）的键与 Grafana 配置（compose.yaml 的 lgtm 服务）的对应：

| secrets 键 | Grafana 环境变量 | 说明 |
| --- | --- | --- |
| `GF_SMTP_HOST` | `GF_SMTP_HOST` | `host:port`，如 `email-smtp.us-east-1.amazonaws.com:587`；未配置时为 `mailpit:1025` |
| `GF_SMTP_USER` / `GF_SMTP_PASSWORD` | 同名 | SMTP 凭证 |
| `GF_SMTP_FROM` | `GF_SMTP_FROM_ADDRESS` | 发件地址（SES 须为已验证身份；Gmail 须为该账号） |
| `GF_SMTP_STARTTLS` | `GF_SMTP_STARTTLS_POLICY` | `MandatoryStartTLS`（587 推荐）/ `OpportunisticStartTLS`（缺省）/ `NoStartTLS` |
| —（部署脚本设置） | `GF_SMTP_SKIP_VERIFY` | 配置了 `GF_SMTP_HOST` 时为 `false`（校验证书），Mailpit 时 `true`；prod 固定 `false` |
| `ALERT_WEBHOOK_URL` | 同名 | 配置后部署脚本设 `ALERT_RECEIVER=shop-email-webhook`，同时发邮件与 webhook（迭代 4 用户决定 #2 的通用 webhook 保留） |

外部可达待 SMTP：推荐 **AWS SES SMTP**（SES 控制台验证发件域名或地址 → 创建 SMTP 凭证 → `GF_SMTP_HOST=email-smtp.<region>.amazonaws.com:587`、`GF_SMTP_STARTTLS=MandatoryStartTLS`；新账号处于 SES 沙箱时只能发给已验证的收件人，需先验证 alert@voyageseekllc.com 或申请移出沙箱）；过渡可用 **Gmail 应用专用密码**（账号开启两步验证 → 生成应用专用密码 → `smtp.gmail.com:587`，`GF_SMTP_FROM` 为该 Gmail 地址）。业务邮件（验证码等，`MAIL_*`）可与告警共用 SES 凭证。

修改 secrets 后须带 `OBS=1` 重新部署（staging：`OBS=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh`；prod 每次部署都强制重建 lgtm）：lgtm 重建时重新读取环境变量与 provisioning 文件。

webhook 负载为 Grafana 标准 webhook JSON（`status`、`alerts[].labels.alertname / severity`、`annotations.summary / runbook_url`）。Slack 入站 webhook、企业 IM 机器人或值班工具（PagerDuty Events API 等）需要各自的格式时：Slack 可直接用 Grafana 的 Slack 联系点类型（在 `shop-contact-points.yaml` 增加一个 receiver，地址同样从环境变量读取），或在中间加一个转换服务。

### 告警可达（2026-11-02 已达成）

渠道：邮件 `alert@voyageseekllc.com`（用户决定 2026-11-02）。SMTP 已由协调人写入 staging / prod secrets，并用 smtplib 从 staging.secrets 发出测试邮件（服务器接受）；**Grafana 经该 SMTP 实际投递告警尚待在 staging 验证**：

1. `OBS=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh`（lgtm 读取新的 SMTP 配置）；
2. 联系点测试（不制造故障）：Grafana（`http://localhost:13001`）→ Alerting → Contact points → `shop-email` → Test；或 API（`c2hvcC1lbWFpbA` 是 `shop-email` 的 base64url）：
   `curl -u admin:<密码> -X POST -H 'Content-Type: application/json' http://localhost:13001/apis/notifications.alerting.grafana.app/v1beta1/namespaces/default/receivers/c2hvcC1lbWFpbA/test -d '{"integration":{"uid":"shop-email","type":"email","version":"v1","settings":{"addresses":"alert@voyageseekllc.com","singleEmail":true}}}'`
3. 真实告警：临时停掉 staging worker（`docker stop shop-staging-worker-1`，约 3 分钟后 `worker 实例全部不可用` P1 触发），确认邮箱收到 firing，`docker start shop-staging-worker-1` 后收到 resolved；
4. 在本页记录验证时间与结果。

staging 验证记录（2026-11-02，协调人）：`OBS=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh` 后 lgtm 读到 SMTP（mail.oqumail.com:587，STARTTLS）；第 2 步联系点 `shop-email` 测试通知经 Grafana SMTP 发往 alert@voyageseekllc.com，API 返回 success（7.2 秒）；第 3 步停 `shop-staging-worker-1`：40 秒 Pending、161 秒 Alerting（P1“worker 实例全部不可用”，发 firing 邮件），221 秒启动 worker，341 秒恢复 Normal（发 resolved 邮件）。用户确认 alert@voyageseekllc.com 收到全部 4 封（连通性测试、TestAlert、worker firing、worker resolved），“告警可达”达成。此前另用 smtplib 从 staging.secrets 发出连通性测试邮件，服务器接受。完成前上线检查表的“告警可达”不记为达成。生产上线后对 prod Grafana 再做第 2 步。

staging 复验（2026-11-10，协调人，main 572f3ea，36 条规则全部加载）：13:04 UTC 停 `shop-staging-opensearch-1`，13:05 Pending，13:08 Firing（P2“OpenSearch 不可用”，`for: 3m`），13:08:23 联系点 `shop-email` 经 SMTP 投递成功（3.3 秒，无错误）；13:08 启动 OpenSearch，13:09 回到 Normal，13:13:23 投递 resolved。用户确认 alert@voyageseekllc.com 收到两封。查投递结果：`curl -u admin:<密码> http://localhost:13001/api/alertmanager/grafana/config/api/v1/receivers` 的 `lastNotifyAttempt` / `lastNotifyAttemptError`。同次在 `/otel-lgtm/grafana/data/log/grafana.log` 发现 9 条规则的注解模板展开失败（`$$labels`，见 iteration-5 #601），已改为 `.Labels` / `.Values` 并由 `scripts/check-alert-rules.py` 拦截。

本地验证（2026-11-02，临时容器 i4prod-lgtm + i4prod-mailpit）：先用旧 provisioning 文件启动（联系点 `shop-mailpit`、`shop-webhook`），再换新文件、同一数据卷重建：联系点变为 `shop-email` / `shop-email-webhook` / `shop-webhook`，`shop-mailpit` 被删除，通知策略 receiver = `shop-email`；全新数据卷启动结果相同（删除不存在的联系点不报错）；对 `shop-email` 发测试通知，Mailpit 收到 `grafana-alerts@example.test -> alert@voyageseekllc.com | [FIRING:1] TestAlert Grafana`（`GF_SMTP_STARTTLS_POLICY=OpportunisticStartTLS`）。

## 规则表

阈值来源：非功能与安全基线。`for` 为持续时间，`窗口` 为查询区间。

| uid | 级别 | 条件 | 处置 |
| --- | --- | --- | --- |
| shop-web-down | P1 | 没有可抓取的 web 实例，持续 2 分钟 | [incidents](incidents.md#全站不可用--web-或-worker-全部不可用) |
| shop-worker-down | P1 | 没有存活的 worker 实例，持续 2 分钟（“worker 任务数为 0 持续 2 分钟”） | 同上 |
| shop-db-redis-down | P1 | MySQL 或 Redis 健康检查失败，持续 1 分钟 | [数据库故障](incidents.md#数据库故障) |
| shop-checkout-5xx | P1 | 结算 / 提交 / 支付确认接口 5 分钟 5xx 比例 > 5%（且请求 ≥ 20） | [5xx](incidents.md#下单与支付链路-5xx) |
| shop-payment-success-drop | P1 | 技术口径支付成功率 15 分钟 < 95%（排除卡拒绝、风控拦截；请求 ≥ 10） | [支付渠道故障](incidents.md#支付渠道故障) |
| shop-latency-pdp / -cart | P2 | 10 分钟内超过 300 毫秒的请求 > 5%（p95 不达标），持续 5 分钟 | [延迟](incidents.md#延迟-slo-不达标) |
| shop-latency-checkout | P2 | 结算页操作超过 800 毫秒 > 5% | 同上 |
| shop-latency-submit | P2 | 提交订单超过 1.5 秒 > 5% | 同上 |
| shop-api-5xx | P2 | 全部接口 10 分钟 5xx > 2% | [5xx](incidents.md#下单与支付链路-5xx) |
| shop-event-backlog | P2 | 最早未完成事件等待 > 15 分钟，持续 5 分钟 | [事件积压](incidents.md#事件积压) |
| shop-job-heartbeat | P2 | 任务距上次成功（无则开始跟踪时间）> 3 个周期；本轮有候选且全部失败不算成功 | [心跳](incidents.md#定时任务心跳缺失) |
| shop-job-items-failed | P2 | 任务最近 1 小时有逐条失败（`job_items_failed_total`），持续 15 分钟 | [逐条失败](incidents.md#定时任务逐条失败) |
| shop-consistency-diff | P2 | 钱货巡检有未处理差异（`report_consistency_open`） | [对账与巡检](incidents.md#对账与巡检差异) |
| shop-reconcile-diff | P2 | 金额一致性巡检（`report_amount_check_open`）或每日对账汇总（`report_recon_total_diffs`）有未处理差异（报表模块，切片 1） | 同上 |
| shop-payment-reconcile-diff | P2 | 支付渠道日对账有未处理差异（`shop_payment_reconcile_open_diffs{provider}`，跨日待核对的不算） | [对账与巡检差异](incidents.md#对账与巡检差异) |
| shop-refund-failed | P2 | 30 分钟内有退款失败 | [退款失败](incidents.md#退款失败) |
| shop-refund-exception | P2 | 1 小时内新增退款异常待办（`shop_payment_refund_exceptions_total{type}`：成功后又失败 / 自动重发超限 / 渠道已全额退款；首次登记才计数） | [退款异常](incidents.md#退款异常成功后又失败--重发超限--渠道已退) |
| shop-payment-channel-auth | P1 | 10 分钟内出现支付渠道鉴权 / 权限失败（`shop_payment_channel_errors_total{kind="auth"}`） | [支付渠道故障](incidents.md#支付渠道故障) |
| shop-channel-breaker-payment | P1 | stripe / paypal 熔断 5 分钟内打开过（`shop_channel_breaker_state`） | [渠道熔断打开](incidents.md#渠道熔断打开) |
| shop-channel-breaker-degraded | P2 | stripe-tax / easypost / easypost-address 熔断 5 分钟内打开过 | [渠道熔断打开](incidents.md#渠道熔断打开) |
| shop-channel-breaker-ai | P2 | octopus（AI 模型）熔断 5 分钟内打开过 | [渠道熔断打开](incidents.md#渠道熔断打开) |
| shop-payment-backfill-truncated | P2 | 渠道事件补拉超过 50 页被截断（`shop_payment_event_backfill_truncated_total`） | 同上 |
| shop-dispute-surge | P2 | 24 小时拒付率（正式拒付开立数 / 支付成功数）> 0.75%（Stripe 预警线）且开立 ≥ 3 笔；或 24 小时开立 ≥ 10 笔（不论比率） | [拒付激增](incidents.md#拒付激增) |
| shop-dispute-rate-critical | P1 | 24 小时拒付率 > 0.9%（Visa VDMP 预警线）且开立 ≥ 5 笔 | 同上 |
| shop-webhook-signature | P2 | 某 webhook 10 分钟内 400 / 401 > 10%（且 ≥ 3 次） | [验签失败](incidents.md#webhook-验签失败) |
| shop-label-failure-rate | P2 | 1 小时打单失败率 > 10%（且失败 ≥ 3） | [EasyPost](incidents.md#easypost-故障) |
| shop-tax-fallback | P2 | Stripe Tax 开启时 10 分钟内出现备用税率估算 | [税务降级](incidents.md#税务降级) |
| shop-policy-static-fallback | P2 | 10 分钟内买家站政策页回退静态内容（LogQL，Loki 数据源） | [政策页回退静态内容](incidents.md#政策页回退静态内容) |
| shop-opensearch-down | P2 | OpenSearch 健康检查失败，持续 3 分钟 | [搜索降级](incidents.md#搜索降级) |
| shop-search-degraded | P2 | 查询熔断打开，或 5 分钟内有买家搜索走了 MySQL 降级（含强制降级开关），持续 5 分钟 | [搜索降级](incidents.md#搜索降级) |
| shop-search-index-write-failed | P2 | 10 分钟内有索引写入失败，持续 5 分钟 | [磁盘水位](incidents.md#opensearch-磁盘水位与写入失败) |
| shop-opensearch-disk | P2 | OpenSearch 磁盘使用率 > 80%，持续 10 分钟（早于 85% 低水位） | 同上 |
| shop-opensearch-write-blocked | P2 | 集群或索引有写入块，持续 2 分钟 | 同上 |
| shop-notification-send-failed | P2 | 15 分钟内有通知最终没发出（重试用尽或载荷过期、验证码临时故障、PENDING 卡住） | [通知发送失败](incidents.md#通知发送失败) |
| shop-sms-daily-cap | P2 | 15 分钟内有短信验证码因全站每日上限被拒（中国站，cn-#97） | [短信验证码到达每日上限](incidents.md#短信验证码到达每日上限) |
| shop-messaging-rejected-rate | P2 | 15 分钟内邮件被渠道拒绝 > 5 封且占比 > 20%，持续 5 分钟 | [通知发送失败](incidents.md#通知发送失败) |
| shop-jvm-heap | P2 | 堆使用率 > 90%，持续 10 分钟 | [OOM](incidents.md#内存与-oom) |
| shop-restart-loop | P2 | 30 分钟内重启 ≥ 2 次（疑似 OOM） | 同上 |
| shop-supply-wallet-low | P2 | 供应商余额只够 < 3 天平均采购（`shop_supply_wallet_days_left`，平台 SPI S9） | [供应商余额与资金对账](incidents.md#供应商余额与资金对账) |
| shop-supply-recon-diff | P2 | 供应商余额流水对账有次日复核仍不平的差异（`shop_supply_recon_open_diffs`） | 同上 |
| shop-b2b-site-publish-failed / -unavailable / -drift | P2 | B2B 站点发布失败、不可用而召回待下架、站点漂移（LogQL） | [b2b-site](b2b-site.md) |
| shop-b2b-inquiry-5xx | P2 | 10 分钟内询盘提交、附件上传、聊天留联系方式有 5xx（503 不算；不设最小请求数） | [询盘接口 5xx](b2b-chat.md#询盘接口-5xx) |
| shop-chat-ai-degraded | P2 | 10 分钟内聊天 AI（回答或翻译）连续 5 次失败而停用（LogQL） | [CHAT_AI_DEGRADED](b2b-chat.md#chat_ai_degraded) |
| shop-chat-ai-budget | P2 | 聊天 AI 的角色预算或 AI 总预算本月用完（LogQL） | [CHAT_AI_BUDGET_EXHAUSTED](b2b-chat.md#chat_ai_budget_exhausted) |
| shop-chat-followup-overdue | P3 | 有会话置待跟进超过 30 分钟（LogQL） | [CHAT_FOLLOWUP_OVERDUE](b2b-chat.md#chat_followup_overdue) |
| shop-db-pool-pending | P3 | 有请求等待数据库连接，持续 5 分钟 | [数据库故障](incidents.md#数据库故障) |
| shop-host-disk | P2 | 主机任一真实磁盘已用 > 80%，持续 10 分钟（`job="host"`） | [主机资源与备份](incidents.md#主机资源与备份) |
| shop-host-disk-critical | P1 | 主机任一真实磁盘已用 > 90%，持续 5 分钟 | 同上 |
| shop-host-memory | P2 | 主机可用内存 < 10%，持续 10 分钟 | 同上 |
| shop-redis-memory | P2 | Redis 用到 maxmemory 的 80%，持续 10 分钟（未设 maxmemory 的环境不计算） | 同上 |
| shop-backup-full-stale | P2 | 距上次全量备份成功（含上传）> 26 小时（只有跑备份 cron 的主机有这个指标） | 同上 |
| shop-backup-binlog-stale | P2 | 距上次 binlog 复制成功 > 30 分钟 | 同上 |
| shop-watchdog | P3 | 常开（`vector(1)`），标签 `watchdog=true`，只发联系点 `shop-heartbeat` | [外部心跳](#外部心跳) |

拒付率口径：卡组织与 Stripe 按自然月、以当月拒付数 / 当月交易数计；告警用 24 小时滑动窗口的开立数 / 支付成功数近似，目的是尽早发现激增，月度拒付率以 Stripe Dashboard 为准。表达式已用 promtool 单元测试验证（1% → P2、0.5% → 不告警、低量 10 笔 → 两条均告警、高量 10 笔 / 2400 笔 → 只 P2）。

## 外部心跳

告警都由同一台主机上的 Grafana 发出：主机整台挂了、网络断了或 Grafana 自己出问题时，一封告警也发不出来（稳定性评估 2026-12-19 第 6 项）。
补救是“死人开关”：常开告警 `shop-watchdog` 每 5 分钟经联系点 `shop-heartbeat` POST 一次 `ALERT_HEARTBEAT_URL`，外部心跳服务（如 healthchecks.io，
周期 5 分钟、宽限 10 分钟）超时没收到就发邮件到 alert@。它和 GitHub 托管 runner 上的外部探测 `prod-uptime`（[automation.md](automation.md)）互补：
探测看买家能不能打开网站，心跳看告警链路本身是否活着。

- 配置：心跳服务新建检查、复制 ping 地址，写进 secrets 文件 `ALERT_HEARTBEAT_URL=https://hc-ping.com/<uuid>`，重新部署（lgtm 重建才读到）。
- 未配置时投到不可达地址 `alert-heartbeat.invalid`，只在 Grafana 日志里记投递失败，不影响其他告警。
- 验证：Grafana → Alerting → Contact points → `shop-heartbeat` → Test，心跳服务显示收到；停 lgtm 15 分钟应收到心跳服务的邮件。

## 主机与 Redis 指标

| 指标 | 来源 | 说明 |
| --- | --- | --- |
| `node_filesystem_{avail,size}_bytes{mountpoint}`、`node_memory_*`、`node_cpu_seconds_total` 等 | alloy `prometheus.exporter.unix`（`job="host"`） | 宿主机 /proc、/sys、/ 只读挂进 alloy（compose.yaml）；容器 overlay、tmpfs 与 Docker 自己的挂载点已排除 |
| `redis_memory_used_bytes`、`redis_memory_max_bytes`、`redis_evicted_keys_total` 等 | alloy `prometheus.exporter.redis`（`job="redis"`） | `redis_memory_max_bytes` = maxmemory，生产 384 MB（`REDIS_MAXMEMORY`，deploy/compose.prod.yaml） |
| `shop_backup_last_success_timestamp_seconds{kind=full\|binlog}` | `scripts/ops/mysql-backup.sh` 成功后写 `{BACKUP_DIR}/metrics/*.prom` | alloy textfile 采集；上传钩子失败不更新 |

数据保留：Prometheus 15 天且不超过 5 GB（`PROMETHEUS_RETENTION_TIME` / `PROMETHEUS_RETENTION_SIZE`）；Loki 15 天（`deploy/docker/grafana/loki-config.yaml`）；Tempo 用镜像缺省 14 天。

## 指标清单（应用侧）

| 指标 | 来源 | 说明 |
| --- | --- | --- |
| `http_server_requests_seconds_{bucket,count,sum}{uri,method,status}` | Spring Boot | 桶边界 50ms…10s，含 SLO 阈值 0.3 / 0.8 / 1.5 秒（`management.metrics.distribution.slo`） |
| `deadline_scan_last_success_seconds{job}` | `JobHeartbeat.success` | 任务最近成功的 epoch 秒 |
| `deadline_scan_period_seconds{job}`、`deadline_scan_tracking_since_seconds{job}` | `JobScheduleMetrics`（worker 启动时按 `@Scheduled` + `@SchedulerLock` 登记） | 周期与开始跟踪时间 |
| `event_publication_incomplete`、`event_publication_oldest_incomplete_age_seconds` | `EventPublicationMetrics`（worker） | 查询失败为 -1 |
| `event_publication_dead` | `EventPublicationMetrics`（worker，变更 iteration-5 #822） | 待处理的事件死信条数（补投到 `shop.events.resubmit-give-up-attempts` 次被放弃、还没有手动重投的），查询失败为 -1。任何 > 0 即 P2：有事件被放弃，需人工排查监听器后在后台“定时任务 / 事件死信”重投，见 [事件被放弃](incidents.md#事件被放弃死信) |
| `shop_dependency_up{component=db\|redis\|opensearch}` | `DependencyHealthMetrics` | 1 UP / 0 DOWN / -1 未注册 |
| `shop_search_breaker_state`、`shop_search_degraded_total{reason=unavailable\|forced}` | `SearchMetrics`（web） | 熔断状态 0 关闭 / 1 半开 / 2 打开；买家搜索走 MySQL 降级的次数 |
| `shop_search_index_write_failed_total{op=incremental\|rebuild}` | `SearchMetrics` | 索引写入失败次数，预注册为 0 |
| `shop_search_disk_used_percent`、`shop_search_write_blocked` | `SearchMetrics`（worker 的 `search.cluster-probe` 每分钟更新） | 数据节点最高磁盘使用率；是否有写入块（1 / 0）；未巡检或查询失败 -1 |
| `shop_notification_send_failed_total{reason=retry_exhausted\|sync_temporary\|stale_pending}` | `NotificationSendMetrics` | 最终没发出的通知数，预注册为 0；不含模板与收件人 |
| `shop_channel_breaker_state{channel}`、`shop_channel_breaker_rejected_total{channel}` | common `ChannelCircuitBreaker` | channel = stripe / paypal / stripe-tax / easypost / easypost-address；0 关闭、1 半开、2 打开。stripe-tax 没配密钥时不注册（不装配税务引擎；M4 起由 SPI 运行时按提供方 code 建，有密钥时启动即注册），easypost-address 在 address-verifier = stub 时不注册（M3 起 easypost、easypost-address 也由 SPI 运行时按提供方 code 与分组建，启动即注册） |
| `shop_event_listener_active`、`shop_event_listener_waiting` | common `ListenerConcurrencyLimit` | 事件监听器正在运行与排队的数量，上限 `shop.events.listener-concurrency`。waiting 长期不为 0 且 `event_publication_oldest_incomplete_age_seconds` 增长时调大上限或连接池 |
| `shop_event_listener_slow_active`、`shop_event_listener_slow_waiting` | common `ListenerConcurrencyLimit`（慢通道） | 同步调模型的监听器的运行与排队数量，上限 `shop.events.slow-listener-concurrency`（变更 iteration-5 #817）。waiting 长期不为 0 说明模型慢或上限太小 |
| `shop_trade_pay_amount_mismatch_total` | trade `OrderPaymentListener` | 到账金额或币种与应付不符的次数（变更 iteration-5 #821）。**任何增长即 P1**：订单未推进、款已收，客服待办里有一张 `PAY_AMOUNT_MISMATCH` 系统工单，人工核对后补差或在“支付与退款”里退款 |
| `shop_payment_refund_idempotent_mismatch_total` | payment `RefundEngine` | 同一业务幂等键再次请求退款但金额、币种或原交易不同的次数（变更 iteration-5 #831）。任何增长即 P2：实际退的是第一次的金额，按日志里的退款单号核对售后单 / 取消单应退多少，差额在“支付与退款”里补退或追回 |
| `shop_orders_created_total`、`shop_orders_created_amount_total{currency}`、`shop_orders_closed_total` | `BusinessEventMetrics`（领域事件，提交后计数） | 金额仅用于看板 |
| `shop_payments_total{outcome,reason,class}` | 同上 | class = ok / business（卡拒绝、风控）/ technical |
| `shop_refunds_total{outcome,permanent}` | 同上 | |
| `shop_disputes_opened_total{reason}`、`shop_disputes_closed_total{outcome}`、`shop_early_fraud_warnings_total` | 同上（DisputeOpened / DisputeClosed / EarlyFraudWarningReceived） | 只计正式拒付（发卡行问询不发事件不计）；reason 为 Stripe 拒付原因（未知记 other）；outcome = WON / LOST / ACCEPTED，败诉 = LOST + ACCEPTED |
| `shop_label_attempts_total{outcome,reason,mode}` | 履约 `LabelService` | outcome = success / failed / superseded |
| `shop_tax_fallback_total{stripe_enabled}` | `channel-tax` `TaxProviderService` | stripe_enabled = false 表示开关关闭的预期降级，不告警 |
| `report_amount_check_open`、`report_recon_total_diffs`、`report_recon_zero_diff_streak` | 报表模块（切片 1） | 金额巡检未处理差异、每日对账差异合计、连续零差异天数 |
| `shop_payment_reconcile_open_diffs{provider}` | payment `ReconcileMetrics`（worker） | 渠道日对账未处理差异（OPEN）条数，1 分钟内复用，查询失败 -1 |

## 规则静态校验（变更 iteration-5 #456）

`python3 scripts/check-alert-rules.py`（进 script-tests 门禁，`scripts/test_check_alert_rules.py`）：规则结构、runbook 小节存在、每条 PromQL 过 promtool（docker 跑 `prom/prometheus:v2.55.1`）、规则与看板引用的指标确实由代码注册（`noDataState: OK` 的规则引用不存在的指标时永远不触发、也不报错）。框架指标用脚本里的 `FRAMEWORK_METRICS` 白名单，新规则用到新的框架指标时在那里加全名。只证明能加载、指标存在，实际触发要在 staging 做。

## 本地验证记录（2026-11-02，临时 compose 项目 i4drill）

见 [docs/perf/iteration-4.md](../perf/iteration-4.md#附告警验证) 的“告警验证”一节：规则 22 条全部加载、`health=ok`；未启动 OpenSearch → `OpenSearch 不可用`（P2）触发并投递到 Mailpit；切换为 webhook 联系点后同一告警投递到临时 webhook 接收端；停止 worker → `worker 实例全部不可用`（P1）pending 2 分钟后触发并投递 webhook，恢复后收到 resolved；任务心跳规则在 OpenSearch 不可用时只对 `search.index-bootstrap` 触发并投递到 Mailpit。
