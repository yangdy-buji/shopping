# shop-plugin-invoice-nuonuo — 诺诺电子发票接入包

> 规格：中国站设计 §5.8（`docs/design/01-总纲/23-中国站（vsshop.cn）.md`）；变更 `docs/design-changes/cn-site.md` cn-#38；计划 `docs/plans/cn-site.md` C3-4b；运维 `docs/runbook/cn-tax-invoice.md`；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-invoice` 1.0 的 `InvoiceProvider`（包 code `invoice-nuonuo`，提供方 code `nuonuo`，`critical=false`）。能力 ISSUE、QUERY、SPECIAL；不声明 RED、CALLBACK（数电红字确认单与推送验签的官方字段未确认，平台转人工红冲、靠查询轮询）。HTTP 用 JDK `HttpClient`，签名 `NuonuoCodec`（HmacSHA1，自写，不引诺诺 SDK），JSON 用包私有的 Jackson。

## 连接
- 凭证 `appKey`、`appSecret`（诺诺开放平台自用型应用）。
- 参数：`seller-tax-no`（销方税号，也是请求头 userTax）、`clerk`（开票员）、`base-url`（缺省生产网关；沙箱 `https://sandbox.nuonuocs.cn/open/v1/services`）、`token-url`、`push-mode`（缺省按抬头联系方式）、`callback-url`、`connect-timeout-ms` / `read-timeout-ms`。
- 凭证与销方税号、开票员齐全 health 才 UP（不访问诺诺）。

## 行为要点
- accessToken 经平台令牌缓存（键 `access-token`），24 小时有效、提前 10 分钟重取；诺诺限 30 天 50 次，换取时记 INFO 日志；网关报 0703xx / 0704xx 或 HTTP 401 / 403 时清缓存并报 AUTH_FAILED。
- 开蓝票：订单号 = 平台请求号，E0000 受理；E9106（订单号重复）按订单号查询后按受理返回原流水号；其他业务码为 `Rejected`（原因码按描述关键词归类，描述里的购方信息换成 ***）；070201 / 070204 限流，040102 / 0203 与 5xx、连接中断可重试；读超时为结果未知（查询的读超时可重试）。
- 单价 = 含税金额 ÷ 数量（8 位小数），税额与不含税金额照用平台拆好的数。
- 查询按订单号：2 已开具（数电票号码取 allElectronicInvoiceNumber，没有用 invoiceNo），20 / 21 开具中，22 / 24 失败（failCause），3 / 31 作废；空结果为查无。
- 日志不记报文（含购方信息）。

## 依赖
provided：shop-spi-invoice、bmf、spring-context、slf4j-api。私有：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）。

## 测试
`NuonuoInvoiceProviderTckTest`（发票 TCK）；`NuonuoFlowTest`（签名向量（与第三方 SDK 一致，官方原文未确认）、请求头与查询串、报文字段与金额、token 只换一次且鉴权错误后重换、查询与状态对应、专票与拒开原因、读超时分类）。应答形状 `NuonuoStubs`（取自诺诺文档与第三方 SDK，沙箱联调后以实际为准）。
