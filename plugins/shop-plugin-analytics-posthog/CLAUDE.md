# shop-plugin-analytics-posthog — PostHog 接入包（包 code `analytics-posthog`，提供方 `posthog`）

> 规格：引流页「交易漏斗分析」；计划 `docs/plans/platform-spi-wave3.md` K2；设计变更 `docs/design-changes/platform-spi.md` #429–#439；包的工程约定见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-analytics` 的 `AnalyticsSinkProvider`：服务端事件批量采集（`POST {host}/batch/`）与漏斗查询（`POST {host}/api/projects/{id}/query/`，FunnelsQuery）。不用 PostHog 的 Java SDK（自带后台线程与内存队列，包里禁止自建线程；平台已有发件箱、重试与分批）。HTTP 用 JDK `HttpClient`，Jackson 3 是私有依赖（`privateArtifacts` 三项，同 tax-stripe）。非关键包：加载失败或 PostHog 不可用时事件留在发件箱重试，下单与支付不受影响。

## 行为
- 连接（`application.yml` 的 `posthog-main`）：凭证 `projectKey`（采集）、`personalApiKey`（漏斗查询，缺时查询抛 AUTH_FAILED 且不发请求）；参数 `host`（缺省 `https://us.i.posthog.com`，dev / staging 为 `http://posthog-mock:12115`）、`project-id`、`timeout-ms`（缺省 5000）。固定 HTTP/1.1，不在包内重试。
- 采集：每条事件带 `uuid` = 平台事件 id（PostHog 按它去重）、`timestamp`、`distinct_id`、`properties`（数字与布尔按原类型，另加 `$lib = vsmall-server`）。一批超过 500 条抛 INVALID_REQUEST、不发请求。
- 错误：429 → RATE_LIMITED（retry-after 秒，缺省 60）；401 / 403 → AUTH_FAILED；402 → QUOTA_EXHAUSTED；采集的 400 / 413 → 整批 `Rejected`；其余 4xx（查询）→ INVALID_REQUEST；5xx、网络错误、超时 → RETRYABLE。消息只有操作与状态码。
- 漏斗：步骤按 `order`（没有时按出现顺序）对应；有分组的二维结果取第一组；结果条数与步骤数不符 → RETRYABLE。
- health 只看 `projectKey` 是否配置，不访问 PostHog。

## 测试
- `PosthogSinkProviderTckTest extends AnalyticsSinkProviderTck`（录制服务器按 PostHog 线格式应答，不需要 key）。
- `PosthogSinkProviderTest`：线格式（uuid、timestamp、数字与布尔类型、$lib）、漏斗请求（Bearer、项目 id、FunnelsQuery）与按 order 解析、缺个人 key 不发请求、402。
- app：`AnalyticsPackageIntegrationTest`（从 zip 加载、平台类加载器上没有包的类、经运行时采集与漏斗查询）、`AnalyticsFunnelIntegrationTest`。

## 规则
- 不在包里写用户可见文案、不记事件属性值与访客标识。
