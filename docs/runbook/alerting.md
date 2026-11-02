# 告警与看板

依据：非功能与安全基线 §3（SLO）、§5（可观测性、worker 心跳）、§6（分级）；迭代 4 用户决定 #1（环境无关、在 staging 做实）、#2（先接通用 webhook）。

## 组成

| 部分 | 文件 | 说明 |
| --- | --- | --- |
| 指标 | 应用 `/actuator/prometheus`（管理端口 8081） | Micrometer：HTTP（按 SLO 阈值分桶）、JVM、Hikari、任务心跳、事件积压、依赖健康、业务计数。OTel 代理只导出链路（`OTEL_METRICS_EXPORTER=none`） |
| 采集 | `deploy/docker/alloy/config.alloy` | alloy 发现本 compose 项目（`SHOP_COMPOSE_PROJECT`）的 web / worker 容器，每 15 秒抓取，remote write 到 lgtm 内的 Prometheus；`job` = web / worker |
| 告警规则 | `deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml` | Grafana 统一告警，24 条，PromQL；随 otel-lgtm 启动加载（文件夹 `shop`，界面上不可编辑，改规则走合并请求） |
| 联系点与通知策略 | `deploy/docker/grafana/provisioning/alerting/shop-contact-points.yaml` | `shop-webhook`（通用 webhook）与 `shop-mailpit`（本环境 Mailpit）；按 severity 分路由与重复间隔 |
| 看板 | `deploy/docker/grafana/dashboards/*.json` | `shop / 交易健康`（业务漏斗、下单与支付、错误率、p95、事件与任务心跳）、`shop / 应用资源`（依赖健康、JVM、CPU、连接池、重启） |

规则与看板只用 PromQL 和应用自带指标，不绑定运行环境：AWS 阶段可原样用于 Amazon Managed Prometheus / Grafana（ADOT 的 prometheus receiver 抓同一端点），或按同样的表达式改写为 CloudWatch 告警（设计原写 CloudWatch → SNS，见设计变更 iteration-4 #60）。

## 启用（dev / staging）

可观测性栈随 `OBS=1` 部署启动：

```bash
OBS=1 scripts/deploy-dev-local.sh                       # dev：Grafana http://localhost:3001
OBS=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh    # staging：Grafana http://localhost:13001（deploy/env/staging.env 的 GRAFANA_PORT）
```

内存：lgtm 上限 1 GiB（`LGTM_MEM_LIMIT`）、alloy 256 MiB；dev 与 staging 同时开启约多占 2.5 GiB，本机 12 GB 上按需开启（staging 做实时优先 staging）。

### 联系点

| 情况 | 行为 |
| --- | --- |
| 未配置 webhook（默认） | 告警发到本环境 Mailpit（收件人 `ALERT_EMAIL_TO`，默认 oncall@example.test），dev `http://localhost:8025`、staging `http://localhost:18025` 查看；**告警可达待用户提供渠道** |
| 配置了 webhook | 在仓库外的 secrets 文件（`~/.config/yuanyuan/{env}.secrets`）加一行 `ALERT_WEBHOOK_URL=https://…`，重新 `OBS=1` 部署；部署脚本自动设 `ALERT_RECEIVER=shop-webhook` |

webhook 负载为 Grafana 标准 webhook JSON（`status`、`alerts[].labels.alertname / severity`、`annotations.summary / runbook_url`）。Slack 入站 webhook、企业 IM 机器人或值班工具（PagerDuty Events API 等）需要各自的格式时：Slack 可直接用 Grafana 的 Slack 联系点类型（在 `shop-contact-points.yaml` 增加一个 receiver，地址同样从环境变量读取），或在中间加一个转换服务。

### 告警可达（外部条件）

用户提供 Slack webhook 或邮件后：

1. 写入 secrets 文件并重新部署（见上）；
2. 制造一次告警验证：临时停掉 worker（`docker stop {project}-worker-1`，约 3 分钟后 `worker 实例全部不可用` P1 触发），确认渠道收到 firing 与恢复后的 resolved；
3. 在本页记录验证时间与结果。完成前上线检查表的“告警可达”不记为达成。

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
| shop-job-heartbeat | P2 | 任务距上次成功（无则开始跟踪时间）> 3 个周期 | [心跳](incidents.md#定时任务心跳缺失) |
| shop-consistency-diff | P2 | 钱货巡检有未处理差异（`trade_consistency_open`，迁到报表模块后为 `report_consistency_open`） | [对账与巡检](incidents.md#对账与巡检差异) |
| shop-reconcile-diff | P2 | 金额一致性巡检（`report_amount_check_open`）或每日对账汇总（`report_recon_total_diffs`）有未处理差异（报表模块，切片 1） | 同上 |
| shop-refund-failed | P2 | 30 分钟内有退款失败 | [退款失败](incidents.md#退款失败) |
| shop-dispute-surge | P2 | 24 小时拒付率（正式拒付开立数 / 支付成功数）> 0.75%（Stripe 预警线）且开立 ≥ 3 笔；或 24 小时开立 ≥ 10 笔（不论比率） | [拒付激增](incidents.md#拒付激增) |
| shop-dispute-rate-critical | P1 | 24 小时拒付率 > 0.9%（Visa VDMP 预警线）且开立 ≥ 5 笔 | 同上 |
| shop-webhook-signature | P2 | 某 webhook 10 分钟内 400 / 401 > 10%（且 ≥ 3 次） | [验签失败](incidents.md#webhook-验签失败) |
| shop-label-failure-rate | P2 | 1 小时打单失败率 > 10%（且失败 ≥ 3） | [EasyPost](incidents.md#easypost-故障) |
| shop-tax-fallback | P2 | Stripe Tax 开启时 10 分钟内出现备用税率估算 | [税务降级](incidents.md#税务降级) |
| shop-opensearch-down | P2 | OpenSearch 健康检查失败，持续 3 分钟 | [数据库故障](incidents.md#数据库故障) |
| shop-jvm-heap | P2 | 堆使用率 > 90%，持续 10 分钟 | [OOM](incidents.md#内存与-oom) |
| shop-restart-loop | P2 | 30 分钟内重启 ≥ 2 次（疑似 OOM） | 同上 |
| shop-db-pool-pending | P3 | 有请求等待数据库连接，持续 5 分钟 | [数据库故障](incidents.md#数据库故障) |

拒付率口径：卡组织与 Stripe 按自然月、以当月拒付数 / 当月交易数计；告警用 24 小时滑动窗口的开立数 / 支付成功数近似，目的是尽早发现激增，月度拒付率以 Stripe Dashboard 为准。表达式已用 promtool 单元测试验证（1% → P2、0.5% → 不告警、低量 10 笔 → 两条均告警、高量 10 笔 / 2400 笔 → 只 P2）。

## 指标清单（应用侧）

| 指标 | 来源 | 说明 |
| --- | --- | --- |
| `http_server_requests_seconds_{bucket,count,sum}{uri,method,status}` | Spring Boot | 桶边界 50ms…10s，含 SLO 阈值 0.3 / 0.8 / 1.5 秒（`management.metrics.distribution.slo`） |
| `deadline_scan_last_success_seconds{job}` | `JobHeartbeat.success` | 任务最近成功的 epoch 秒 |
| `deadline_scan_period_seconds{job}`、`deadline_scan_tracking_since_seconds{job}` | `JobScheduleMetrics`（worker 启动时按 `@Scheduled` + `@SchedulerLock` 登记） | 周期与开始跟踪时间 |
| `event_publication_incomplete`、`event_publication_oldest_incomplete_age_seconds` | `EventPublicationMetrics`（worker） | 查询失败为 -1 |
| `shop_dependency_up{component=db\|redis\|opensearch}` | `DependencyHealthMetrics` | 1 UP / 0 DOWN / -1 未注册 |
| `shop_orders_created_total`、`shop_orders_created_amount_total{currency}`、`shop_orders_closed_total` | `BusinessEventMetrics`（领域事件，提交后计数） | 金额仅用于看板 |
| `shop_payments_total{outcome,reason,class}` | 同上 | class = ok / business（卡拒绝、风控）/ technical |
| `shop_refunds_total{outcome,permanent}` | 同上 | |
| `shop_disputes_opened_total{reason}`、`shop_disputes_closed_total{outcome}`、`shop_early_fraud_warnings_total` | 同上（DisputeOpened / DisputeClosed / EarlyFraudWarningReceived） | 只计正式拒付（发卡行问询不发事件不计）；reason 为 Stripe 拒付原因（未知记 other）；outcome = WON / LOST / ACCEPTED，败诉 = LOST + ACCEPTED |
| `shop_label_attempts_total{outcome,reason,mode}` | 履约 `LabelService` | outcome = success / failed / superseded |
| `shop_tax_fallback_total{stripe_enabled}` | `channel-tax` `TaxProviderService` | stripe_enabled = false 表示开关关闭的预期降级，不告警 |
| `trade_consistency_open{check}`、`trade_consistency_violations_total{check}` | 交易钱货巡检 | 切片 1 合并后迁为 `report_consistency_open{check}` |
| `report_amount_check_open`、`report_recon_total_diffs`、`report_recon_zero_diff_streak` | 报表模块（切片 1） | 金额巡检未处理差异、每日对账差异合计、连续零差异天数 |

## 本地验证记录（2026-11-02，临时 compose 项目 i4drill）

见 [docs/perf/iteration-4.md](../perf/iteration-4.md#附告警验证) 的“告警验证”一节：规则 22 条全部加载、`health=ok`；未启动 OpenSearch → `OpenSearch 不可用`（P2）触发并投递到 Mailpit；切换为 webhook 联系点后同一告警投递到临时 webhook 接收端；停止 worker → `worker 实例全部不可用`（P1）pending 2 分钟后触发并投递 webhook，恢复后收到 resolved；任务心跳规则在 OpenSearch 不可用时只对 `search.index-bootstrap` 触发并投递到 Mailpit。
