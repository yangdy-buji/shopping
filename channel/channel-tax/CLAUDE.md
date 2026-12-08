# channel-tax — 税务渠道（平台侧编排；Stripe Tax 在接入包里）

> 迭代 2 切片 2 实现。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
税务渠道的平台侧编排层（平台 SPI 计划 M4 起）：领域模块调用的 `TaxProvider` 门面、引擎选择与降级、冷却期、州规定费用、税务交易表（tax_transaction / tax_reversal）都在这里；Stripe Tax 的 REST 客户端在接入包 `plugins/shop-plugin-tax-stripe`（包 code `tax-stripe`，提供方 code `stripe-tax`），经 SPI 运行时调用，平台不再有 Stripe 适配器类。详见设计分页：06-交易（计价·计税步骤）；专题 01-系统交互 §1（channel 的 tax 子包）；非功能与安全基线 §4（Stripe Tax 降级）。

## 包结构
- `com.yuanyuan.channel.tax.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.channel.tax` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.channel.tax.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 2）。设计：06-交易“计价流水线（Java）”TaxProvider；专题“价格与金额一致性”§4.3（TAX、REGULATORY_FEE）；非功能与安全基线 §4；`docs/design-changes/iteration-2.md` #12、#13。
- `TaxProvider`（只被 trade 调用，ArchUnit 守护）：
  - `quote(TaxRequest)`：按拆单分组（子单）各算一次（Stripe Tax 一次计算只有一个发货地）；返回各分组 calculationId、行税、运费税、州规定费用；引擎超时 / 不可用按州基础税率（sys_config）估算并 `estimated = true`，不拒单
  - `commit(calculationId, orderNo)`：支付成功后按子单提交为税务交易，幂等键 calculationId
  - `reverse(orderNo, refundNo, lines)`：按行冲回（运费行 lineRef = SHIPPING:{子单号}），幂等键 refundNo
  - 改地址 `adjust` 随迭代 3
- `TaxError`（CHANNEL_TAX_*）

## 实现（迭代 2 切片 2；`docs/design-changes/iteration-2.md` #53–#55、#58；平台 SPI 计划 M4 改为经接入包，platform-spi #820–#829）
- `application.TaxProviderService`（TaxProvider 唯一实现，门面签名不变）：配置了引擎密钥（`TaxEngine` 已装配）且功能开关 `tax.stripe` 打开时按子单调引擎；网络 / 超时 / 429 / 5xx / 鉴权失败 / 熔断打开 / 包不可用 / 响应不一致 → 该子单降级为州基础税率估算（estimated、无 calculationId，provider = STRIPE_TAX / MIXED / FALLBACK）；地址无法定位 → CHANNEL_TAX_ADDRESS_INVALID；`tax.fallback.enabled = false` 时不估算 → CHANNEL_TAX_UNAVAILABLE
- `application.TaxEngine`（平台内部接口，方法对应契约 `TaxEngineProvider` 的端口，模型沿用平台 DTO）与 `TaxEngineException`（UNAVAILABLE / ADDRESS_INVALID / REJECTED，加 `outage`、`reason`，与迁移前 `StripeApiException` 的状态位逐项对应）
- `application.SpiTaxEngine`：经 `SpiInvoker.provider(TaxEngineProvider, 身份)` 调接入包；身份一律用站点身份 `shop.biz.site-identity`（缺省 `vsmall.2c`；门面不带身份，M4-1 方案 A；`TaxRequest` 没加 `bizCode`：A7 守护 `BizCodeConstructorGuardTest` 要求带 bizCode 的 api record 只有规范构造器，加了就得改 trade 的调用点，卡里写了 trade 不改）；绑定在根身份 `2c` 的 `capabilities.tax.providers: [stripe-tax]`，连接 `stripe-tax-main`；应税金额在这里扣优惠；幂等键 `commit-{calculationId}`、`reverse-{冲回单号}-{被冲回交易}`（换交易即换键，iteration-4 #411） 由这里生成；`translate` 是 SpiException → TaxEngineException 的对应表
- `application.TaxEngineConfiguration`：`shop.channel.tax.stripe.api-key` 非空才装配 `SpiTaxEngine`（与迁移前「有密钥才创建客户端」同口径），并提前建运行时熔断 `stripe-tax`（指标启动即注册）
- `application.FallbackTaxEngineProvider`：备用税率表，平台默认实现（code `fallback`，只能计算），进程内直接调用、不经运行时：引擎没配、开关关闭、包被停用或加载失败、熔断打开、引擎故障时都走它
- `application.TaxSettings`：运行参数（经 SysConfig 读，30 秒缓存，热调）`tax.fallback.state-rates` / `freight-taxable-states` / `nontaxable-tax-codes` / `enabled`、`tax.regulatory-fee.rules`；解析失败沿用上一次有效值
- `domain.FallbackTaxCalculator`（子单税只舍入一次再用 Allocator 分到行）、`domain.RegulatoryFees`（州规定费用规则，ORDER / SHIPMENT，两条路径共用）
- commit：INSERT IGNORE PENDING → 引擎 → 条件更新 COMMITTED（保存各行 original_line_item）；reverse：按 refund_no 幂等，整笔 / 部分冲回；commit / reverse 失败抛异常（交易的事件发布登记重试），外部调用不包在数据库事务内
- 配置：`shop.channel.tax.stripe.api-key`（STRIPE_TAX_API_KEY，缺省 STRIPE_API_KEY）、`base-url`、`timeout`、`retries` 仍是唯一来源，连接 `shop.biz.connections.stripe-tax-main` 引用它们（凭证 `env:shop.channel.tax.stripe.apikey`）

## 运维指标（迭代 4 切片 3）
- 按备用税率估算时计数 `shop_tax_fallback_total{stripe_enabled}`（MeterRegistry 以 setter 可选注入；`stripe_enabled=true` 才是“税务降级启用”告警，开关关闭的预期降级不告警）

## 测试
- 单测：`TaxProviderServiceTest`（选择逻辑、费用合并、提交与冲回幂等分支、运行参数解析；引擎用 `TaxEngine` 替身）、`SpiTaxEngineTest`（异常对应表、DTO → 契约模型）、`FallbackAndFeesTest`、`ZipFallbackRatesTest`
- 集成（app）：`TaxPromotionIntegrationTest`（stripe-mock v0.206.0 + MySQL）、`com.yuanyuan.channel.tax.application.TaxCircuitBreakerTest`（真实运行时 + 接入包 + JDK HttpServer，从本模块搬去）、`com.yuanyuan.spi.tax.TaxEngineIntegrationTest`（包从 zip 加载、stripe-mock 暂停时按备用税率收单含 PR 11.5%、备用关闭时报不可用、停用包走平台默认实现）
- 请求形态与错误分类的测试在接入包（`StripeTaxEngineProviderTest`、`StripeTaxWireParityTest`、TCK）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读；SysConfig / FeatureFlags 接口来自 shop-common-core）。另依赖纯计算库 shop-pricing-core（Allocator）、SPI 运行时 shop-spi-runtime 与税务契约 shop-spi-tax（平台 SPI 计划 M4）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-tax）：tax_transaction、tax_reversal。运行参数与功能开关属于 config 模块，种子迁移 owner 为 config。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥由运行时按连接凭证引用读取，平台只判断「配没配」
- 不在平台里写 Stripe 的请求与解析（ArchUnit「Stripe Tax 的渠道实现类不在平台」）；改请求形态改接入包并更新线格式样本

## review-money（2026-11-02）
- `TaxProviderService.reverse` 拆为 plan / isFullReversal / committedLines（adjust 共用 committedLines），行为不变

## 切片 U3（变更 iteration-5 #253）
- `TaxSettings.fallbackRates`：sys_config tax.registered-states 维护后，未登记或未到生效日期的州备用税率按 0；空数组不改变行为。Stripe Tax 不受此参数影响

## 非功能收尾 N（变更 iteration-5 #450、#452）
- （M4 起改由 SPI 运行时执行，见文末）`StripeTaxClient.breaker`：calculate、createTransaction、createReversal 经过熔断（渠道 stripe-tax）。打开抛 status = 0 的 StripeApiException（circuit_open），调用方分支不变：计价走备用税率，提交与冲回抛 CHANNEL_TAX_UNAVAILABLE 由事件发布登记重试。响应不一致（inconsistent_response）与 4xx 不算故障
- 2xx 空响应或非 JSON：按网络错误（malformed_response，重试带同一幂等键，计价降级）
- 计价冷却（UAT E32，变更 iteration-5 #751）：计价时渠道故障（`StripeApiException.outage()`：不可用且不是响应不一致）后，`tax.stripe.failure-cooldown`（sys_config，默认 PT60S，0 = 不冷却）内计价不再调 Stripe、直接降级（同一次计价的后续分组也跳过），降级关闭时照常 CHANNEL_TAX_UNAVAILABLE。只作用于 quote，commit / reverse 不受影响；状态在进程内
- 测试 `application/TaxCircuitBreakerTest`

## 一期剩余功能 G（变更 iteration-5 #538）
- tax.fallback.zip-rates：`FallbackRates.rate(state, zip)` 最长邮编前缀 > 州 > 无法估算；未登记州的前缀同样不生效；测试 `application/ZipFallbackRatesTest`

## 验证修复（变更 iteration-5 #591）
- JDK HttpClient 指定 `HTTP_1_1`：dev / 测试指向明文模拟服务，默认 HTTP_2 会发 h2c 升级（模拟服务目前忽略升级头，Next.js 这类服务会断连，见 web-buyer #590）

## 平台 SPI 计划 M4（platform-spi #820–#829）
- Stripe Tax 迁成接入包：契约 `spi/shop-spi-tax`（`TaxEngineProvider`），包 `plugins/shop-plugin-tax-stripe`，TCK `com.yuanyuan.spi.tck.tax.TaxEngineProviderTck`。不保留旧实现、没有切换开关（总控决定 W5-1）；回退只能关 `tax.stripe`、停用 `tax-stripe` 包（两者都走备用税率）或回退代码
- 熔断 `stripe-tax` 由运行时按契约方法上的 `@SpiOperation` 执行（计算、提交、冲回经过，读交易行不经过）；`响应不一致` 与其余 4xx 不计入；配置键 `shop.channel.breaker.stripe-tax.*` 不变

## 中国站 C0-3（变更 cn-#1、cn-#22）
- 备用税与州规定费用按请求币种算：`FallbackTaxCalculator.currencyOf(group)`（第一个行金额的币种，没有取运费、再没有取站点币种）；测试 `FallbackAndFeesTest#fallbackTaxFollowsTheRequestCurrency`
- `TaxProviderService` 写 tax_transaction 的币种用站点币种

## 中国站 C3-4a 价内含税（变更 cn-#37）
- `TaxProviderService.setInclusive`（`shop.site.tax-inclusive`，profile cn 为 true）：打开后 `quote` 只走 `CnInclusiveTaxEngineProvider`（code `cn-inclusive`，进程内）——应付税 0、estimated = false、没有 calculationId，`GroupTax.inclusive` 带行与运费的价内税额与税率；`reverse` 直接返回，`adjust` 只重算
- 税率表 `TaxSettings.inclusiveRates()`（后台保存时 platform-config 用同一解析器校验）（运行参数 `tax.cn-inclusive.rates`，解析在 common-core `InclusiveTaxRates`，格式错误沿用上次有效值）；行税码或运费没配税率抛 `CHANNEL_TAX_RATE_MISSING`
- api：`TaxProvider.GroupTax` 末尾加 `Inclusive`（保留 7 参旧构造器）
- 测试：`TaxProviderServiceTest#inclusive*`；app 中国站整链 `inclusiveTaxSplitsTaxOutOfCnyPrices`

## 中国站 C3-4b 电子发票渠道（变更 cn-#38）
- 对外 `api.InvoiceChannelApi`（只给 invoice 模块，C3-4c）：`issue(IssueInvoiceCommand)`、`red(RedInvoiceCommand)` → `Submission`（ACCEPTED / REJECTED / RETRY / UNKNOWN / UNSUPPORTED，渠道错误不抛）、`query(requestNo)` → `Lookup`（FOUND / NOT_FOUND / RETRY / UNSUPPORTED）、`redSupported()`；DTO 不暴露契约类型，`Title` / 命令的 toString 不含抬头信息。
- 实现 `application.InvoiceChannelService`：经 `SpiInvoker.provider(InvoiceProvider, 站点身份)` 调发票接入包（中国站绑定 `nuonuo`，连接 `nuonuo-main`），单据号为请求号；命令不合格（契约构造器拒绝）为 REJECTED / `REQUEST_INVALID`；SpiException 分类见 `result`。
- 依赖加 `shop-spi-invoice`；ArchUnit「电子发票契约只经 channel-tax 调用」。
- 测试：`InvoiceChannelServiceTest`（分类与 DTO 转换）；中国站整链 `CnSiteIntegrationTest#nuonuoIssuesAnInvoiceOnceAndQueriesIt`。

## C3-4c（cn-#39）
- `InvoiceChannelApi` 只给 invoice 模块用（ArchUnit「开票渠道只给 invoice 模块用」）；channel-tax 的调用方为 trade（税务计价）与 invoice（电子发票）。
- 发布基线 F07 修复（iteration-4 #410）：`adjust` 重新提交新计算的 reference 为“子单号-改地址单号”（`recommitReference`；`commit(calculationId, orderNo, reference)`），Stripe 要求 reference 全局唯一；`reverse` 与 `adjust` 的 `tax_reversal` PENDING / COMPLETED（及原交易 REVERSED）经 `TransactionTemplate`（REQUIRES_NEW，`setTransactionManager`）单独提交，需要的行在内层读出（外层可重复读看不到内层提交）

## 全局 review 中优先级（变更 iteration-5 #846）
- `commit` 的 tax_transaction PENDING 与 COMMITTED 经 `inOwnTx`（REQUIRES_NEW）单独提交，与 reverse / adjust 一致；调用方（交易的税务监听已不持事务）回滚不丢已在 Stripe 建好的交易。测试 app `TaxPromotionIntegrationTest#commitRecordSurvivesTheCallersRollback`
