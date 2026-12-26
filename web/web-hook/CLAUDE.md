# web-hook — Webhook /webhooks/…

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
Webhook /webhooks/…。详见设计分页：API 与鉴权规范 §10；专题 01-系统交互。

## 包结构
- `com.yuanyuan.web.hook.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.web.hook` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.web.hook.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
（暂无）

## 接口（迭代 2 切片 3）
- `POST /webhooks/stripe`（`payment.StripeWebhookController`）：原始字节请求体 + 小写请求头原样交给 PaymentWebhookApi；验签失败 400（变更 #66）；不走会话与 CSRF（CsrfFilter / AccessInterceptor 只作用于 /api）
- `POST /webhooks/logistics/{provider}`（`logistics.LogisticsWebhookController`，迭代 3 切片 1）：原样交给 LogisticsWebhookApi（EasyPost X-Hmac-Signature 验签、收件箱、发布 ChannelTrackingEvent 等）；验签失败 / 未知 provider 400

## 接口（迭代 3 切片 5）
- `POST /webhooks/support/{provider}`（`support.SupportWebhookController`）：原始字节 + 小写请求头交给 channel-open SupportWebhookApi；验签失败与未配置的工具 400
- 平台 SPI 计划 M2（platform-spi #880–#899）：`POST /webhooks/support/{code}/{connectionId}`（同一控制器，`code` 不区分大小写）按连接验签，`/webhooks/support/{provider}` 保留为默认连接的别名（W5-9，不删）；连接不存在按验签失败 400，工具暂时不可用 503；两条路径共用收件箱去重

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、channel-payment、channel-logistics、channel-open、channel-messaging、supply（平台 SPI S3）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: web-hook）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不编排资金链路（由交易模块 CheckoutApplicationService 完成）；不另写一套可执行操作判定，原样透传各领域 ActionPolicy

## 共用
- `WebhookRequests`：请求头名小写、空请求体转空字节（三个入口共用，测试 `WebhookRequestsTest`）

## 迭代 5 切片 5E
- `payment/PayPalWebhookController`：`POST /webhooks/paypal` 原样转交 PaymentWebhookApi（provider = paypal；验签在 channel-payment，失败 400，验签接口不可用 5xx）
- `supply/SupplyWebhookController`（平台 SPI S3，platform-spi #334）：`POST /webhooks/supply/{providerCode}/{connectionId}` 原始字节与小写请求头交给 `SupplyInboxApi`（接入包验签 → 收件箱 → 应答体）；验签失败 401、供应链未开通或连接不存在 404、接入包暂不可用 503；应答体按接入包给的内容返回

## 中国站 C3-2（变更 cn-#32）
- `PaymentWebhookController`：`WebhookAck.responseBody` 不为空时回 200 text/plain 原样正文（支付宝 `success`，重复与忽略也回），否则照旧 JSON 回执；支付宝通知是表单，请求体按原始字节读
- 测试 `payment/PaymentWebhookControllerTest`

## 中国站 C3-3a（变更 cn-#33）
- `LogisticsWebhookController`：`WebhookAck.responseBody` 不为空时按 `responseContentType` 原样回 200（快递鸟 JSON 应答，重复与忽略也回），否则照旧 JSON 回执

## 顺丰路由推送（变更 cn-#126）
- `LogisticsWebhookController` 加 `/webhooks/logistics/{code}/{connectionId}/{token}`：推送没有签名，地址末段的密钥放进 `LogisticsWebhookApi.PATH_TOKEN_HEADER` 转交接入包核对；请求自带的同名头丢弃。密钥不进网关日志与链路（span 的 `url.path` 覆盖为 `***`），不要在这条路径上记完整 URL
