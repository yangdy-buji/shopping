# shop-spi-invoice — 电子发票能力契约

> 规格：中国站设计 §5.8（`docs/design/01-总纲/23-中国站（vsshop.cn）.md`）；SPI 规范页「能力提供方的统一外形」；计划 `docs/plans/cn-site.md` C3-4b；设计变更 `docs/design-changes/cn-site.md` cn-#38。

## 职责
电子发票服务商（诺诺，以后百望）与平台之间的契约：接口、标准模型、能力枚举，不含实现。接入包（`plugins/shop-plugin-invoice-*`）以 provided 依赖；平台只有 channel-tax 以 compile 依赖（发票属税务，不新增渠道模块；ArchUnit「发票契约只经 channel-tax 调用」），业务模块经 channel-tax 的 `InvoiceChannelApi` 使用。

## 对外
- `InvoiceProvider extends CapabilityProvider`（`@SpiContract(capability = "invoice", version = "1.0")`）：必备 `invoices()`（`InvoicePort`：`issue(ctx, InvoiceIssueRequest) → InvoiceSubmission`、`query(ctx, requestNo) → Optional<InvoiceResult>`）；可选 `red()`（`RedPort.reverse(ctx, InvoiceRedRequest)`）、`callbacks()`（`CallbackPort.parse(ctx, headers, body)`）。
- 能力 `InvoiceCapability`：ISSUE、QUERY ↔ 开票端口；RED ↔ 红冲端口；CALLBACK ↔ 回调端口；SPECIAL（数电专票）不对应端口。
- 模型：`InvoiceIssueRequest(requestNo, kind, buyer, lines, remark, requestedAt)`（`total()`、`totalTax()`）、`InvoiceTitle`（个人 / 单位，单位须 15–20 位税号；toString 不含名称、税号、联系方式）、`InvoiceLine`（19 位税收分类编码、数量、含税金额、税率、税额）、`InvoiceRedRequest`（全额红冲，原因 RETURN / WRONG_ISSUE / SERVICE_STOPPED / ALLOWANCE）、`InvoiceSubmission`（密封：`Accepted(requestNo, providerSerialNo)`、`Rejected(requestNo, reasonCode, message)`）、`InvoiceResult`、`InvoiceStatus`（PROCESSING / ISSUED / FAILED / VOIDED）、`InvoiceKind`、`InvoiceReasons`、`InvoiceTimeouts`。

## 约定
- 开票异步：提交只表示受理，结果靠查询或推送。请求号即幂等键，同一请求号不重复开具；服务商没有该请求号时查询返回空（结果未知后据此判断可安全重提）。
- 行金额含税、已扣优惠，税额用平台价内含税拆出的数（包不重算）；部分退款 = 全额红冲 + 按剩余金额重开。
- 错误：网络 / 5xx / 繁忙 RETRYABLE，限流 RATE_LIMITED，凭证或 token 无效 AUTH_FAILED（包清令牌缓存），写请求读超时 UNKNOWN_OUTCOME，提交前不合格 INVALID_REQUEST；服务商明确拒开是 `Rejected`（不是异常）。
- 购方名称、税号、手机、邮箱不进 toString、异常消息与日志。

## 依赖与测试
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。`InvoiceContractTest`；行为由 shop-spi-tck 的 `invoice.InvoiceProviderTck` 校验。

## 规则
小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
