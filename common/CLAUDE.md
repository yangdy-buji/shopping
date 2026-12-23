# shop-common — 公共库

> 规格：总纲 §11“表结构与接口的通用约定”；API 与鉴权规范 §3–§5；非功能与安全基线 §5。

## 职责
各模块共用的、依赖 Spring 的基础设施组件。不属于任何 Modulith 模块，不含业务规则。
纯 Java 的值对象与接口（Money、Quantity、错误码、分页、DomainEvent、PiiMasker、SysConfig 等）在 shop-common-core，本模块依赖并传递它。

## 内容
- `common.pii`：`PiiLogValueMasker`（logback JSON 编码器掩码）
- `common.idempotency`：`RedisIdempotencyStore`（Idempotency-Key 入口幂等）
- `common.event`：`ConsumedEventGuard`（监听器按 eventId 幂等，consumed_event 表）
- `common.job`：`JobHeartbeat`（定时任务心跳指标 `deadline_scan_last_success_seconds`；迭代 4 追加 `expect(job, period)` 上报周期与开始跟踪时间，供“超过 3 个周期未成功”告警，由 app 的 JobScheduleMetrics 在 worker 启动时调用）
- `common.web`：`ErrorBody`、`GlobalExceptionHandler`、`SecurityHeadersFilter`（迭代 4：/api、/open、/webhooks、/skills、/v3/api-docs 响应下发 nosniff、X-Frame-Options、frame-ancestors、Referrer-Policy、CORP，HTTPS 时 HSTS；测试 `SecurityHeadersFilterTest`）
- `common.web.auth`：会话主体 `SessionPrincipal`、`Auth`（读会话）、`SessionLogin`（登录时轮换会话 id、写主体索引）、注解 `@RequirePermission` / `@StaffOnly` / `@BuyerOnly` / `@PublicEndpoint`、`AccessInterceptor`（/api/admin 默认拒绝、绝对过期）、`CsrfFilter`（双提交令牌；/api/buyer/v1/catalog/ 与 /api/buyer/v1/site/ 下的安全方法不下发令牌 Cookie，可被 CDN 缓存）
- `common.crypto`：`AesGcmSecretCipher`、`SecurityKeys`（`shop.security.data-key` / `hmac-key`，懒加载，只有用到的模块要求配置）
- `common.storage`：`S3ObjectStorage`（`ObjectStorage` 接口在 shop-common-core）——预签名 PUT、服务端写入（`put`，发品协议转存抓取的图片）与公开地址；配置 `shop.storage.s3.*`（配置了 bucket 才装配）。签名包含 host：`public-endpoint` 为浏览器可达地址，`endpoint` 为服务端地址；`auto-create-bucket` 仅本地与 dev（启动后后台重试建桶并允许匿名读）。放在这里而不是某个 channel 模块：对象存储是托管基础设施（与 MySQL、Redis 同类），商品图片、发品上传、售后凭证、导出文件都要用
- `CommonConfiguration`：自动装配以上组件

## 归属的表
`consumed_event`、`event_publication_dead`（infra，见 `db/table-owners.yml`）；`EventDeadLetterStore` 另读写框架表 `EVENT_PUBLICATION`。

## 规则
- 新增错误码前缀须先在设计文档登记，再加到 `ErrorCodePrefix`。
- PII 掩码有防回退测试（common-core 的 `PiiMaskerTest`、本模块的 `PiiLogValueMaskerTest`），只能加用例，不能删。
- 不在这里放任何模块的业务代码或 DTO。

## 迭代 4 上线前收尾 A（变更 iteration-4 #120、#121）
- `common.web.TrustedProxyFilter`（WebAuthConfiguration 注册，order HIGHEST_PRECEDENCE，REQUEST / ASYNC / ERROR）：替代 `server.forward-headers-strategy: framework`（应用配置为 none）。对端不在 `shop.security.trusted-proxies`（TRUSTED_PROXIES，默认回环与 Docker 内网 172.16/12、192.168/16）时删除全部转发头；可信时取 X-Forwarded-For 最右侧不可信地址、丢弃 Forwarded / X-Forwarded-Prefix，再交给 Spring 的 ForwardedHeaderFilter 推导 scheme / host。测试 `TrustedProxyFilterTest`
- `common.storage`：`ObjectStorage.presignGet`（上限 `MAX_GET_TTL` 10 分钟）与 `PUBLIC_PREFIXES`（product/、assets/——素材库转存图片，平台 SPI G1b platform-spi #732）；`S3ObjectStorage.ensureBucket` 每次启动幂等写入桶策略，只允许匿名读这两个前缀（售后凭证等私有；static 域网关 `deploy/docker/nginx/templates/domains.conf.template` 同样只反代这两个前缀）。测试 `S3ObjectStorageTest`；MinIO 真实行为见 app `ListingCatalogIntegrationTest#evidenceObjectsArePrivateAndReadableOnlyThroughShortLivedSignedUrls`

## 2026-11-02 core 组 review
- `common.web.RequestPaths`：安全判断（AccessInterceptor、CsrfFilter、SecurityHeadersFilter）一律按规范化路径（解码、去分号参数、合并 //）判断接口区域；原始 `getRequestURI()` 可用 `/api;x/admin/…`、`/api/%61dmin/…` 绕过前缀比较。回归 `web/auth/AccessPathBypassTest`（MockMvc）
- `RedisIdempotencyStore.release` 只删除处理中（`P|`）记录（Lua 原子比较删除），迟到的释放不抹掉已完成结果；回归 `RedisIdempotencyStoreTest#lateReleaseDoesNotEraseCompletedResult`
- common-core `PiiRedactor` 递归处理集合 / Map / Optional / 数组中的 record；回归 `PiiRedactorTest#masksRecordsInsideCollections`

## review 跟进 C（2026-11-02，分支 fix/review-tx-followup，变更 iteration-4 #191）
- `event/NoLockRetry`：方法或类标注后 `TransientLockRetryInterceptor` 不整段重跑（同步调用了尚不幂等外部渠道的监听器）；线程中断时停止重试并保留中断标志
- 测试 `event/TransientLockRetryInterceptorTest`（标注方法 / 类、预先中断、退避中被中断）

## 提示文案 I18N（变更 iteration-4 #230–#232）
- `i18n.I18nConfiguration`（自动配置，先于 Boot 的 MessageSource / WebMvc 自动配置）：`messageSource`（basename `i18n/messages`，UTF-8、不回退系统 Locale、始终 MessageFormat）、`localeResolver`（Accept-Language，支持列表 `shop.i18n.supported-locales` 默认 en-US，第一个为默认）、`ShopMessages`（解析与回退，绝不返回空）
- `GlobalExceptionHandler` 构造注入 `ShopMessages`，错误体 message 按请求 Locale 解析；日志记 code 与 key。malformed 与 405 文案进资源
- 测试 `i18n/ShopMessagesTest`（测试资源 `i18n/messages_fr.properties` 证明加一个文件即生效、不支持语言回退英文、自定义文案原样返回）

## 提示文案 I18N 第二阶段 · Y 组（变更 iteration-4 #274、#275）
- `CsrfFilter(secure, ShopMessages, LocaleResolver)`：拒绝文案 key `COMMON_FORBIDDEN.common.sessionExpired`，Locale 由 localeResolver 解析（过滤器早于 DispatcherServlet），英文与 JSON 形状不变；测试 `CsrfFilterTest#rejectionMessageIsLocalized`
- Bean Validation 字段消息：Boot 校验器已用同一 messageSource 插值，资源覆盖 `jakarta.validation.constraints.{NotBlank,NotEmpty,NotNull}.message`（新增约束注解时补 key）；测试 app `ValidationMessageI18nTest`

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #333）
- `common.cache.LocalCacheInvalidation`：进程内缓存跨实例失效广播；`RedisCacheInvalidation`（PUBLISH shop:cache-evict:{topic}，专用 `cacheInvalidationListenerContainer`）/ `InProcessCacheInvalidation`（无 Redis）。缓存所有者本实例先清再 broadcast，订阅回调再清；负载不得含个人信息

## 验收修复 A（变更 iteration-5 #300、#303）
- `common.redis.RedisListenerStartup`：所有 RedisMessageListenerContainer 不随容器自动启动，同步试一次，失败后台每 5 秒（`shop.redis.listener-retry-interval`）重试，Redis 连不上不让进程退出。测试 `RedisListenerStartupTest`；app `RedisDownAtStartupIntegrationTest`、`RedisSlowAtStartupIntegrationTest`、`RedisManagedModeIntegrationTest`
- `StorageProperties` 追加 connect / socket / api-call-attempt / api-call 超时（默认 2、30、30、60 秒）

## 验收修复 B（变更 iteration-5 #320–#349）
- `common.job.JobRound` + `JobItemsFailedException`：扫表任务逐条计数（`item()` / `itemFailed()`），由 app 的运行结果拦截器开关；`JobHeartbeat.success` 汇总：有失败累加 `job_items_failed_total{job}`，全部失败抛异常（心跳不更新、job_status FAILED）；没开本轮（web、单测）空操作。测试 `job/JobRoundTest`

## 非功能收尾 N（变更 iteration-5 #450、#454）
- `resilience.ChannelCircuitBreaker`：外部渠道熔断（resilience4j 核心包）。设定读 `shop.channel.breaker.{channel}.*` → `shop.channel.breaker.*` → 基线默认；打开抛调用方给的异常，`CallNotPermittedException` 不外泄；指标 `shop_channel_breaker_state{channel}`、`shop_channel_breaker_rejected_total{channel}`。测试 `resilience/ChannelCircuitBreakerTest`
- `event.ListenerConcurrencyLimit`：TaskDecorator，任务在自己的虚拟线程里等信号量，提交方不阻塞；指标 `shop_event_listener_active`、`_waiting`。测试 `event/ListenerConcurrencyLimitTest`

## 小功能收尾 F2（变更 iteration-5 #500）
- 扩展点执行器 `ExtensionExecutor` 平台 SPI 计划 R3 已移到 shop-spi-runtime（`com.yuanyuan.spi.runtime.ext`，内部经 `SpiInvoker` 执行，Spring 装配在 `SpiRuntimeConfiguration`）；本模块不再有 `common.ext`

## 一期剩余功能 G（变更 iteration-5 #531–#533）
- `job.JobRound.add(n)` / `reported()`：本轮累计处理量（不随心跳清零），大盘用；没上报为空
- `job.JobDeadlineSupport`：有截止字段的任务给大盘的最早截止与按单重放（领域模块实现，web-admin 收集）
- `CsrfFilter.PUBLIC_POLICY_PREFIX`（/api/buyer/v1/policies/ 不下发 XSRF Cookie）

## 平台 SPI 计划 A7（变更 platform-spi #62）
- `log.BizLogContext`：日志 MDC 键 `biz_code`（业务身份）；`open(code)` 返回恢复原值的作用域（try-with-resources），空编码不写
- `log.BizCodeMdcInterceptor` + `CommonConfiguration.moduleListenerBizCodeMdcAdvisor`：所有 `@ApplicationModuleListener` 按参数里第一个带非空身份的 `BizCoded` 事件写 MDC（order +50，在锁重试之外）
- 测试 `log/BizCodeMdcInterceptorTest`；`pii/PiiLogValueMaskerTest#bizCodeInMdcIsWrittenUnmasked`
- `CsrfFilter.TOUCHPOINTS`（/api/buyer/v1/analytics/touchpoints 不校验 CSRF：买家站服务端转发、不带会话；平台 SPI K1，变更 platform-spi #405）

## B2B 步 2（设计 22-B2B 贸易站 §5.1、§8）
- `SessionPrincipal.B2B_CONTACT` / `isB2bContact()`、`Auth.b2bContact` / `b2bContactOptional`、注解 `@B2bContactOnly`（AccessInterceptor 在 /api/b2b/ 校验）；会话 Cookie `SHOP_B2B_SID` 在 app 的 SessionConfiguration
- `CsrfFilter` 覆盖 `/api/b2b/`，没有豁免；写请求另校验 Origin 在 `shop.b2b.allowed-origins`（空列表只在 `shop.env` 为 local / test / dev 时跳过，其余拒绝写并启动 WARN；测试 `B2bOriginWiringTest`）
- `I18nConfiguration`：`/api/b2b/**` 按 `shop.i18n.b2b-locales`（默认 en-US、zh-CN，`languageResolver` 按语言匹配）；区域判断改用 `RequestPaths`
- `web.IpLiterals.canonical`：只认 IP 字面量、不触发 DNS，返回规范写法（web-b2b 取来源 IP 用）

## 中国站 C0-1（变更 cn-#3、cn-#19）
- `common.site.SiteEnvironmentPostProcessor`（C0-2 由 `SiteIdentityEnvironmentPostProcessor` 改名）（`META-INF/spring.factories` 登记，最低优先级）：读 `shop.biz.site-identity` 写入 `SiteIdentity`、`shop.site.currency` 写入 `SiteContext`（C0-2，cn-#1）、`shop.site.business-zone` 写入 `SiteContext.businessZone`（C0-4，cn-#2；没配时补最低优先级缺省属性，定时任务的 `${shop.site.business-zone}` 总能解析）；渠道里取站点身份用 `@Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}")`，不要再写 `${shop.biz.site-identity:vsmall.2c}`

## 中国站 C0-5（变更 cn-#24）
- `SiteEnvironmentPostProcessor` 按 `shop.site.country` 写 `SiteContext.country()`
- `CsrfFilter`：`/api/buyer/v1/geo/` 为公开可缓存前缀，不发 XSRF Cookie

## 中国站 C1-1（变更 cn-#25）
- `web/SiteHostFilter`（`/api/buyer/*`，`shop.site.hosts` 为空不校验，未登记 421 `COMMON_SITE_HOST_UNKNOWN`）；`CsrfFilter.jsonEscape` 改为 public 供其复用。测试 `web/SiteHostFilterTest` 额外主机名取运行参数 `site.extra-hosts`（cn-#83，后台改了即时生效；基础名单为空时仍不校验）。

## 中国站 C2-2（变更 cn-#28）
- `web.ClientHeaders`：请求头常量（`X-Client-Type`、`X-App-Version`、`X-Session-Token`、`X-Device-Id`、Cookie `SHOP_SID`）、`clientType`（miniprogram / app / web）、`headerSession(req, enabled)` 为请求头会话唯一判定（开关开 + `/api/buyer/` + 小程序 / App + 不带 `SHOP_SID`），app 的会话解析器、`CsrfFilter`、web-buyer 登录响应共用
- `web.ClientHeaderFilter`（买家接口）：MDC `clientType` / `appVersion`、指标 `shop_client_requests_total{client_type}`、`shop.client.min-version.{miniprogram,app}` 配了时缺版本或低于下限 426 `COMMON_CLIENT_UPGRADE_REQUIRED`
- `CsrfFilter`：`shop.auth.header-session.enabled` 打开且 `headerSession` 成立时跳过双提交校验
- 测试 `ClientHeadersTest`、`CsrfFilterTest`

## 事件死信与分批清理（变更 iteration-5 #822）
- `event.EventDeadLetterStore`（`CommonConfiguration` 注册，worker 与 web 都有）：`moveExhausted`（未完成且尝试次数到上限的登记移到 `event_publication_dead`，同一事务插入并删除，每批 200，跳过正在投递的）、`list`（不含事件正文）、`requeue`（条件更新占住死信行后放回 `EVENT_PUBLICATION`：状态 FAILED、次数 0；死信行保留作痕迹，`requeued_at` 非空 = 已重投）、`countPending`、`purgeCompleted` / `purgeRequeued`（带 LIMIT 的单条删除，调用方循环）。调用方：app `EventPublicationMaintenanceJob`、`EventPublicationMetrics`，web-admin `EventDeadLetterAdminController`。集成测试 app `EventDeadLetterIntegrationTest`
