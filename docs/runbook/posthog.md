# PostHog（交易漏斗分析）runbook

平台 SPI 计划 K2（设计变更 `docs/design-changes/platform-spi.md` #429–#439）。服务端漏斗事件经 analytics 模块的发件箱 `ana_event_outbox` 由 worker 任务 `analytics.event-forward` 转发给接入包 `analytics-posthog`（`plugins/shop-plugin-analytics-posthog`）；买家站在已同意分析时直接向 PostHog 发三个浏览事件。事件字典 `docs/analytics/events.md`。

## 开关（feature_flag，默认全部关闭）
- `analytics.posthog`：服务端事件写发件箱并转发；后台「流量分析」的漏斗卡片经 PostHog 查询。关闭时不记录、不转发，漏斗显示「未接入」。
- `analytics.posthog.browser`：买家站浏览事件（session_started、product_viewed、out_of_stock_viewed）；还要求后端配置了 `POSTHOG_BROWSER_HOST` 与 `POSTHOG_BROWSER_KEY`。
- `analytics.posthog.replay`：预留，一期不实现会话回放。
- 参数（sys_config）：`analytics.posthog.batch-size`（500）、`analytics.posthog.sent-retention`（P7D）、`analytics.posthog.give-up-after`（PT24H）、`analytics.posthog.funnel-cache`（PT1H）。

PostHog 是第三方：只发已同意分析的访客与用户（先同意制）。**生产打开前须律师确认隐私政策已披露 PostHog**（`docs/legal/review-checklist.md`）。

## 现状（账号到位前）
- dev / staging：compose 的 `posthog-mock`（`deploy/docker/posthog-mock`，本机端口 dev 12115、staging 22115）。后端 `POSTHOG_HOST=http://posthog-mock:12115`，key 引用指向 compose 里的占位值（不是密钥）；买家站浏览事件发到 `http://localhost:12115`（`deploy/env/*.env` 的 `POSTHOG_BROWSER_HOST`）。
- 查看模拟服务收到的事件：`curl -s localhost:12115/_received | jq '.events[] | {event, distinct_id, properties}'`（`?event=order_paid` 过滤）；清空：`curl -X DELETE localhost:12115/_received`；模拟故障：`curl -X POST localhost:12115/_mock/fault -d '{"status":503,"count":3}'`。
- 生产：`deploy/env/prod.env` 已设 `POSTHOG_HOST=https://us.i.posthog.com` 与凭证引用 `secret:prod/posthog/project-key`、`personal-key`；没有 key 时包照常 ACTIVE（非关键），转发失败留在发件箱退避，下单与支付不受影响。

## 接入真实 PostHog
1. 在 PostHog（美国区 `us.posthog.com`）建项目，**在 Billing 设事件量费用上限**；记下项目 id、项目 API key（`phc_…`，公开 key）。另建一个只读的个人 API key（`phx_…`，权限 Query: Read），只给漏斗查询用。
2. 仓库外的 secrets 文件（dev：`~/.config/yuanyuan/dev.secrets`；生产：`prod.secrets`）：`SHOP_SECRET_<环境>_POSTHOG_PROJECT_KEY=<phc_…>`、`SHOP_SECRET_<环境>_POSTHOG_PERSONAL_KEY=<phx_…>`；该环境设 `POSTHOG_HOST=https://us.i.posthog.com`、`POSTHOG_PROJECT_KEY_REF=secret:<环境>/posthog/project-key`、`POSTHOG_PERSONAL_KEY_REF=secret:<环境>/posthog/personal-key`、`POSTHOG_PROJECT_ID=<项目 id>`、`POSTHOG_BROWSER_HOST=https://us.i.posthog.com`、`POSTHOG_BROWSER_KEY=<phc_…>`。不要把个人 key 写进仓库。
3. 部署后核对：`/actuator/health` 的 `spiPlugins` 里 `analytics-posthog` 为 ACTIVE；web / worker 启动日志有 `SPI package analytics-posthog … active`。
4. 管理后台「参数与功能开关」打开 `analytics.posthog`、`analytics.posthog.browser`。

## 复演（K2 卡「待账号到位后复演」）
dev 配真实项目后：浏览器同意分析 → 带 UTM 访问 → 看商品 → 登录 → 加购 → 结算（选地址）→ 支付；等一分钟（转发任务）后在 PostHog 的 Activity 里看到 session_started、product_viewed、cart_item_added、checkout_started、shipping_info_added、order_submitted、order_paid 与 `$identify`，在 Insights 建漏斗看到 8 步；后台「流量分析」漏斗卡片有数（缓存 1 小时）。复演前 K2 只记「对桩通过」。

## 排查
- 发件箱：`SELECT status, name, COUNT(*), MAX(last_error) FROM ana_event_outbox GROUP BY 1, 2`。DROPPED + `no analytics consent` 是未同意（正常）；PENDING 且 `last_error` 为 RETRYABLE / AUTH_FAILED / RATE_LIMITED 是 PostHog 不可用或 key 错；`gave up after …` 是连续失败 24 小时被放弃（有错误日志与指标 `shop.analytics.forward_dropped`）。
- 手动转发一轮：管理后台「定时任务」执行 `analytics.event-forward`。
- 指标：`shop_analytics_pii_dropped_total{event}`（被守卫丢弃的疑似个人信息属性）、`shop_analytics_forward_dropped_total`，以及运行时的 `shop_spi_calls_total{spi="AnalyticsSinkProvider"}`。
- 紧急停止：关开关 `analytics.posthog` / `analytics.posthog.browser`（立即生效），或在「平台配置 → 扩展与接入」停用 `analytics-posthog`（事件留在发件箱）。
