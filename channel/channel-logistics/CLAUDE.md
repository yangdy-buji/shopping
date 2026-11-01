# channel-logistics — 物流渠道（EasyPost）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
物流渠道（EasyPost）。详见设计分页：11-履约与物流；专题 01-系统交互。

## 包结构
- `com.yuanyuan.channel.logistics.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.logistics` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.logistics.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `AddressVerifier`：地址校验。`shop.channel.logistics.address-verifier=stub`（默认，EasyPost 测试 key 到位前）或 `easypost`（`EASYPOST_API_KEY`）；超时 3 秒、不重试，失败抛 `CHANNEL_ADDRESS_VERIFY_UNAVAILABLE`
- EasyPost 连接配置 `shop.channel.easypost.{base-url, api-key, webhook-secret}`（环境变量 `EASYPOST_BASE_URL` / `EASYPOST_API_KEY` / `EASYPOST_WEBHOOK_SECRET`）。dev / staging 在测试 key 到位前指向本地模拟服务 easypost-mock（`deploy/docker/easypost-mock`，接口子集、可预测失败与 webhook 签名见其 README）；切换见 `docs/runbook/easypost-test-mode.md`
- 只被 fulfillment、user（地址校验，设计变更 iteration-1 #4）与 web-hook 调用（ArchUnit）
- 迭代 3 切片 0 契约（实现随切片 1：EasyPost 本地模拟服务与适配器，用户决定 #1；`docs/design-changes/iteration-3.md` #12、#13、#32）：
  - `ChannelLogisticsApi`（只被 fulfillment 调用）：`quote`、`createShipment`（幂等键 package.idempotency_key）、`voidShipment`、`subscribeTracking`、`queryTracking`、`createHandover`；DTO `PostalAddress`（toString 掩码）、`Parcel`、`ShipmentDraft`、`ShipmentOptions`、`RateQuote`、`CreateShipmentCommand` / `Result`、`VoidResult`、`TrackingEvent`、`HandoverResult`
  - `LogisticsProvider`（SPI，只在本模块内部实现与路由）：`code`、`capabilities`、`quote`、`createShipment`、`voidShipment`、`subscribeTracking`、`queryTracking`、`parseWebhook`、`createHandover`
  - `LogisticsWebhookApi`（只被 web-hook 调用）：`receive(provider, headers, body)` 验签 → logistics_webhook_inbox → 同事务发布事件
  - 枚举：`StandardTrackStatus`、`ShipmentDirection`、`VoidStatus`、`LogisticsCapability`、`NotificationKind`；`LogisticsError` 追加 CHANNEL_LOGISTICS_*
  - 事件（shop-events `events.channel.logistics`）：`ChannelTrackingEvent`（`TrackingPoint`）、`ChannelCostAdjustedEvent`、`ChannelVoidResultEvent`；不带原始负载与签收人姓名

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-logistics）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取
