# channel-tax — 税务渠道（Stripe Tax）

> 迭代 2 切片 2 实现。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
税务渠道（Stripe Tax）。详见设计分页：06-交易（计价·计税步骤）；专题 01-系统交互 §1（channel 的 tax 子包）；非功能与安全基线 §4（Stripe Tax 降级）。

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

## 实现（迭代 2 切片 2；`docs/design-changes/iteration-2.md` #53–#55、#58）
- `application.TaxProviderService`（TaxProvider 唯一实现）：配置了 Stripe 密钥且功能开关 `tax.stripe` 打开时按子单调 Stripe Tax；网络 / 超时 / 429 / 5xx / 鉴权失败 / 响应不一致 → 该子单降级为州基础税率估算（estimated、无 calculationId，provider = STRIPE_TAX / MIXED / FALLBACK）；地址无法定位 → CHANNEL_TAX_ADDRESS_INVALID；`tax.fallback.enabled = false` 时不估算 → CHANNEL_TAX_UNAVAILABLE
- `application.TaxSettings`：运行参数（经 SysConfig 读，30 秒缓存，热调）`tax.fallback.state-rates` / `freight-taxable-states` / `nontaxable-tax-codes` / `enabled`、`tax.regulatory-fee.rules`；解析失败沿用上一次有效值
- `domain.FallbackTaxCalculator`（子单税只舍入一次再用 Allocator 分到行）、`domain.RegulatoryFees`（州规定费用规则，ORDER / SHIPMENT，两条路径共用）
- `infrastructure.StripeTaxClient`（REST：calculations、transactions/create_from_calculation、create_reversal、line_items 分页；超时 1.5 秒重试 1 次（UAT E32 由 3 秒下调，变更 iteration-5 #751）；写操作 Idempotency-Key = commit-{calculationId} / reverse-{refundNo}）
- commit：INSERT IGNORE PENDING → Stripe → 条件更新 COMMITTED（保存各行 original_line_item）；reverse：按 refund_no 幂等，整笔 / 部分冲回；commit / reverse 失败抛异常（交易的事件发布登记重试），外部调用不包在数据库事务内
- 配置：`shop.channel.tax.stripe.api-key`（STRIPE_TAX_API_KEY，缺省 STRIPE_SECRET_KEY）、`base-url`、`timeout`、`retries`

## 运维指标（迭代 4 切片 3）
- 按备用税率估算时计数 `shop_tax_fallback_total{stripe_enabled}`（MeterRegistry 以 setter 可选注入；`stripe_enabled=true` 才是“税务降级启用”告警，开关关闭的预期降级不告警）

## 测试
- 单测：`StripeTaxClientTest`（样本响应：逐行映射、对账、重试、错误分类、分页、冲回请求体）、`FallbackAndFeesTest`、`TaxProviderServiceTest`（选择逻辑、费用合并、提交与冲回幂等分支、运行参数解析）
- 集成：app `TaxPromotionIntegrationTest`（stripe-mock v0.206.0 + MySQL）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读；SysConfig / FeatureFlags 接口来自 shop-common-core）。另依赖纯计算库 shop-pricing-core（Allocator）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: channel-tax）：tax_transaction、tax_reversal。运行参数与功能开关属于 config 模块，种子迁移 owner 为 config。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不写业务表、不含业务规则；密钥只在本模块读取

## review-money（2026-11-02）
- `TaxProviderService.reverse` 拆为 plan / isFullReversal / committedLines（adjust 共用 committedLines），行为不变

## 切片 U3（变更 iteration-5 #253）
- `TaxSettings.fallbackRates`：sys_config tax.registered-states 维护后，未登记或未到生效日期的州备用税率按 0；空数组不改变行为。Stripe Tax 不受此参数影响

## 非功能收尾 N（变更 iteration-5 #450、#452）
- `StripeTaxClient.breaker`：calculate、createTransaction、createReversal 经过熔断（渠道 stripe-tax）。打开抛 status = 0 的 StripeApiException（circuit_open），调用方分支不变：计价走备用税率，提交与冲回抛 CHANNEL_TAX_UNAVAILABLE 由事件发布登记重试。响应不一致（inconsistent_response）与 4xx 不算故障
- 2xx 空响应或非 JSON：按网络错误（malformed_response，重试带同一幂等键，计价降级）
- 计价冷却（UAT E32，变更 iteration-5 #751）：计价时渠道故障（`StripeApiException.outage()`：不可用且不是响应不一致）后，`tax.stripe.failure-cooldown`（sys_config，默认 PT60S，0 = 不冷却）内计价不再调 Stripe、直接降级（同一次计价的后续分组也跳过），降级关闭时照常 CHANNEL_TAX_UNAVAILABLE。只作用于 quote，commit / reverse 不受影响；状态在进程内
- 测试 `application/TaxCircuitBreakerTest`

## 一期剩余功能 G（变更 iteration-5 #538）
- tax.fallback.zip-rates：`FallbackRates.rate(state, zip)` 最长邮编前缀 > 州 > 无法估算；未登记州的前缀同样不生效；测试 `application/ZipFallbackRatesTest`

## 验证修复（变更 iteration-5 #591）
- JDK HttpClient 指定 `HTTP_1_1`：dev / 测试指向明文模拟服务，默认 HTTP_2 会发 h2c 升级（模拟服务目前忽略升级头，Next.js 这类服务会断连，见 web-buyer #590）
