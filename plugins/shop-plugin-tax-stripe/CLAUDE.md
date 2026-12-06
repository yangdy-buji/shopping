# shop-plugin-tax-stripe — Stripe Tax 接入包

> 规格：交易页“计价流水线”TaxProvider；专题“价格与金额一致性”§4.3；非功能与安全基线 §4（Stripe Tax 降级）；SPI 规范页“业务包”“迁移方案”；计划 `docs/plans/platform-spi-wave5.md` M4；设计变更 `docs/design-changes/platform-spi.md` #820–#829；如何建包见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-tax` 的 `TaxEngineProvider`（包 code `tax-stripe`，提供方 code `stripe-tax` = 运行时熔断名，`critical=false`：加载失败时平台按备用税率估算，应用照常启动）。移植自平台迁移前的 `channel-tax` `StripeTaxClient`（已删除，不保留旧实现），请求形态逐项不变：POST `/v1/tax/calculations`、`/v1/tax/transactions/create_from_calculation`、`/v1/tax/transactions/create_reversal`，GET 计算与交易的 `line_items` 分页（展开的子列表 `has_more` 时改用列表接口取全）；金额以分收发。

## 连接
- 凭证：`apiKey`（平台按连接 `stripe-tax-main` 注入，引用 `shop.channel.tax.stripe.api-key`，包不读环境变量）。
- 参数：`base-url`（缺省 https://api.stripe.com）、`timeout`（ISO-8601 如 `PT1.5S` 或毫秒数，缺省 1.5 秒，连接与等待响应各用一次）、`retries`（缺省 1）。

## 行为要点
- HTTP 用 JDK HttpClient，固定 HTTP/1.1（iteration-5 #591），不跟随重定向；按超时缓存客户端。表单编码与 Spring `FormHttpMessageConverter` 相同（URLEncoder、UTF-8），线格式由 `StripeTaxWireParityTest` 对照迁移前录制的 `src/test/resources/stripe/wire-golden.txt` 锁定。
- 幂等键由平台给（`commit-{calculationId}`、`reverse-{冲回单号}-{被冲回交易}`（换交易即换键，iteration-4 #411）），重试带同一个键。
- 重试：网络错误、超时、429、5xx、2xx 空响应或非 JSON 重试 `retries` 次；401 / 403 与其余 4xx 不重试。
- 错误分类（契约 `TaxReasons`）：网络错误、5xx、空响应 → RETRYABLE；超时 → UNKNOWN_OUTCOME；429 → RATE_LIMITED；401 / 403 → AUTH_FAILED；地址无法定位（`*location_invalid`、`*address_invalid`）→ BUSINESS_REJECTED(ADDRESS_INVALID)；404 / resource_missing → INVALID_REQUEST(NOT_FOUND)；其余 4xx → INVALID_REQUEST；行或合计对不上 → INVALID_REQUEST(inconsistent_response)。
- 零售配送费以平台规则表为准，响应里的只用于对账（合计 = 行税 + 运费税 + 零售配送费）。
- 地址只在请求体里；日志与异常消息只有分组键、计算 / 交易 id 与 Stripe 错误类型、代码。不打指标、不建线程。

## 依赖
provided：shop-spi-tax、bmf、spring-context、slf4j-api。私有（`privateArtifacts`，进 `lib/`）：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）。

## 测试
- `StripeTaxEngineProviderTckTest`（税务 TCK）
- `StripeTaxEngineProviderTest`（由平台 `StripeTaxClientTest` 迁来，同一批样本：请求组装、逐行映射、对账、重试、错误分类、分页、冲回请求体；另有空响应、超时重试同一幂等键、health）
- `StripeTaxWireParityTest`（与迁移前平台客户端的请求逐项相同）
- 从 zip 加载、经运行时调用：app 的 `TaxEngineIntegrationTest`、`TaxCircuitBreakerTest`、`TaxPromotionIntegrationTest`
