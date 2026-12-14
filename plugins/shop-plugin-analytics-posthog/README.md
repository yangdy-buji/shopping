# shop-plugin-analytics-posthog — PostHog 漏斗分析

| 项 | 值 |
|---|---|
| 包 code | `analytics-posthog` |
| 提供方 | `posthog` |
| 契约 | `shop-spi-analytics` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
服务端交易漏斗事件批量采集到 PostHog（`/batch/`，按平台事件 id 去重），以及后台漏斗报表经 PostHog 查询（FunnelsQuery）。不用 PostHog SDK；平台已有发件箱、重试与分批。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `analytics.providers: [posthog]`，连接 `posthog-main`。中国站、B2B 站不绑定 |
| 功能开关 | **`analytics.posthog`**（缺省关）：关闭时不记录、不转发。只发送已同意分析的访客与用户的事件。打开前须律师确认隐私政策已披露 |
| 凭证 | `projectKey`（采集）→ `SHOP_SECRET_<环境>_POSTHOG_PROJECT_KEY`；`personalApiKey`（漏斗查询）→ `SHOP_SECRET_<环境>_POSTHOG_PERSONAL_KEY`（缺省引用 `secret:<环境>/posthog/project-key`、`personal-key`，可用 `POSTHOG_PROJECT_KEY_REF` / `POSTHOG_PERSONAL_KEY_REF` 改） |
| 参数 | `POSTHOG_HOST`（缺省 `https://us.i.posthog.com`，dev / staging 指 posthog-mock）、`POSTHOG_PROJECT_ID`（漏斗查询需要）、`POSTHOG_TIMEOUT_MS`（5000）、`POSTHOG_ENVIRONMENT`（缺省 `SANDBOX`） |

买家站浏览器直发（开关 `analytics.posthog.browser`，`POSTHOG_BROWSER_HOST` / `POSTHOG_BROWSER_KEY`）不经本包。

## 未启用或不可用时
包被停用、加载失败或 PostHog 不可用时，事件留在 analytics 发件箱退避重试，下单与支付不受影响。没有个人 key 时漏斗查询报鉴权失败、不发请求。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/posthog.md`](../../docs/runbook/posthog.md)
