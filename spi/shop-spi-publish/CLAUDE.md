# shop-spi-publish — 社媒发布能力契约

> 规格：引流页「发布 SPI 与排期发布」（`docs/design/01-总纲/19-引流与流量分析.md`）；SPI 规范页「能力提供方的统一外形」；计划 `docs/plans/platform-spi-wave4.md` G3；设计变更 `docs/design-changes/platform-spi.md` #740 起。

## 职责
发布提供方（聚合服务 Ayrshare、Zernio，以后 Pinterest、Meta、TikTok 直连）与平台之间的契约：接口、标准模型、能力枚举、声明自洽校验，不含实现。接入包（`plugins/shop-plugin-publish-*`）以 provided 依赖；平台只有 growth 模块以 compile 依赖（ArchUnit「社媒发布只经 growth 模块调用」）。

## 对外
- `PublisherProvider extends CapabilityProvider`（`@SpiContract(capability = "publish", version = "1.0")`）：`profile()`、`publish(ctx, PublishRequest) → PublishOutcome`、`status(ctx, ExternalPostRef) → PublishStatus`；可选端口 `metrics()`（`MetricsPort`）、`delete()`（`DeletePort`）、`accountLink()`（`AccountLinkPort`：`connectLink`、`linkedAccounts`）。
- `PublisherProfile(platforms, capabilities)`、`PlatformProfile(platform, formats, maxTextLength, maxMedia, aspectRatios, clickableLinkInPost, nativeScheduling, draftToInbox, dailyCap, cost)`、`DailyCap`（`half()` = 平台每日上限）、`CostModel`。
- `PublishRequest(idempotencyKey = 变体 id, platform, accountRef, text, media, link, title, scheduledAt, draftToInbox)`（toString 不含正文与链接）、`MediaItem`（公开 http(s) 地址）、`PublishOutcome`（密封：`Published(ref, url, platformPostId)`、`Pending(ref, retryAfter)`、`Rejected(reasonCode, message)`）、`ExternalPostRef(id, platform)`、`PublishStatus`、`PostMetrics`。
- 枚举 `Platform`、`PostFormat`、`AspectRatio`、`PublishCapability`（METRICS / DELETE / ACCOUNT_LINK ↔ 端口，NATIVE_SCHEDULING、DRAFT_TO_INBOX、MULTI_PLATFORM 不对应端口）；`PublishProfileValidator`；`PublishReasons`。

## 约定
同一 `idempotencyKey` 重发返回同一帖子；内容被拒是 `Rejected`（不重试）；429 RATE_LIMITED（retryAfter）、5xx / 连接 RETRYABLE（没发出用 notSent）、401 AUTH_FAILED、账号未连接 BUSINESS_REJECTED（原因码 ACCOUNT_NOT_LINKED，平台换提供方）、写请求读超时 UNKNOWN_OUTCOME。令牌由提供方保管，平台只存账号引用。异常与结果不含凭证与个人信息。

## 依赖与测试
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。`PublishContractTest`；行为由 shop-spi-tck 的 `publish.PublisherBehaviorTck` / `PublisherProviderTck` 校验。

## 规则
小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
