# shop-plugin-support-stub — 客服工具通用桩接入包

> 规格：客服页（`docs/design/01-总纲/13-客服（咨询、投诉与纠纷）.md`）“外部工具通用适配”；通用桩协议 `docs/design-changes/iteration-3.md` #133；SPI 规范页“能力提供方的统一外形”“Webhook”；计划 `docs/plans/platform-spi-wave5.md` M2；设计变更 `docs/design-changes/platform-spi.md` #880–#889；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-support` 的 `SupportToolProvider`（包 code `support-stub`，提供方 code `stub`，`critical=false`：加载失败时 webhook 回 503、应用照常启动）。Gorgias / Zendesk 选定前的通用桩（用户决定 #3），移植自平台迁移前的 `channel-open` `StubSupportProvider` 与 `SharedSecretSigner`（平台不保留旧实现），口径逐项不变。

## 连接
- 凭证：`secret`（共享密钥；平台按连接 `support-stub` 注入，读 `shop.channel.support.stub.secret` / 环境变量 SUPPORT_TOOL_STUB_SECRET，包不读环境变量）。为空或没配时一律拒绝。
- 参数：`tolerance-seconds`（签名时间窗，缺省 300）。

## 行为要点
- 验签：`x-support-timestamp`（Unix 秒）+ `x-support-signature` = hex(HMAC-SHA256(secret, ts + "." + body))；比对不分大小写、常量时间；验签在解析之前。失败一律 `INVALID_REQUEST(SIGNATURE_INVALID)`。
- 负载是平台定义的通用 JSON：`id`、`type`（ticket.created / message.created / ticket.closed，其余 `eventType = null`）、`created_at`（不合法取当前时间）、`ticket{id, customer_email, buyer_token, order_no}`、`message{id, from_agent}`；侧栏 `ticket_id`、`customer_email`、`buyer_token`、`order_no`。缺 id / type 或不是 JSON → `MALFORMED_PAYLOAD`；事件 id > 128、会话 id > 64、消息 id > 40 → `FIELD_TOO_LONG`。
- 工单端口：取会话为空，回写字段与删除会话什么都不做（不声明 `EXTERNAL_CALLS`，平台调用记录记 STUBBED）。
- 时间取 `CallContext.clock()`；邮箱只在返回的模型里（toString 掩码），不写日志与异常消息。不打指标、不建线程。

## 依赖
provided：shop-spi-support、bmf、spring-context。私有（`privateArtifacts`，进 `lib/`）：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）。

## 测试
- `StubSupportToolProviderTckTest`（客服工具 TCK）
- `StubSupportToolProviderTest`（由平台 `StubSupportProviderTest` 移植的同一批输入，断言为契约分类；另有签名大小写、能力声明）
- 从 zip 加载、经运行时调用：app 的 `SupportToolIntegrationTest`、`StubSupportProviderTest`、`CsFlowIntegrationTest`、`SecuritySelfCheckIntegrationTest`
