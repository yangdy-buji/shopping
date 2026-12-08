# shop-plugin-logistics-easypost — EasyPost 接入包

> 规格：履约页“物流供应商扩展：Logistics SPI”“EasyPost 适配器映射”；非功能与安全基线 §4（地址校验 3 秒、不重试；面单与轨迹超时）；SPI 规范页“业务包”“迁移方案”；计划 `docs/plans/platform-spi-wave5.md` M3；设计变更 `docs/design-changes/platform-spi.md` #870–#879、#890；如何建包见 `plugins/CLAUDE.md`；本地模拟服务 `deploy/docker/easypost-mock/README.md`；切换真实测试 key 见 `docs/runbook/easypost-test-mode.md`。

## 职责
实现 `shop-spi-logistics` 的 `ShippingProvider`（包 code `logistics-easypost`，提供方 code `easypost` = 运行时熔断名、外呼日志与收件箱的 provider；`critical=false`：加载失败时打单报渠道不可用、地址校验跳过，应用照常启动）。移植自平台迁移前的 channel-logistics `EasyPostLogisticsProvider`、`EasyPostCodec`、`EasyPostSignature`、`EasyPostAddressVerifier`、`AddressClassifier`（已从平台删除，不保留旧实现），请求形态逐项不变：比价 POST `/v2/shipments`、购买 `/v2/shipments/{id}/buy`（rateId 编码 `shp|rate`）、查已购 GET `/v2/shipments/{id}`、作废 `/refund`、轨迹 `/v2/trackers`、交接 `/v2/scan_forms`、地址校验 `/v2/addresses`、webhook X-Hmac-Signature。

## 连接
- 凭证：`apiKey`（为空时仍发请求、认证为 `missing`，同迁移前）、`webhookSecret`（为空时 webhook 一律拒绝）。平台按连接 `easypost-main` 注入，引用 `shop.channel.easypost.api-key` / `webhook-secret`，包不读环境变量。
- 参数：`base-url`（缺省 https://api.easypost.com）、`label-fetch-base-url`（服务端下载面单时改写 host）、`connect-timeout` / `read-timeout`（缺省 3 / 10 秒）、`address-connect-timeout` / `address-read-timeout`（缺省 2 / 3 秒），时长写 ISO-8601 或毫秒数；`carrier-mapping`（平台每次调用下发的「标准码 → EasyPost 码」JSON）。

## 行为要点
- HTTP 用 JDK HttpClient，固定 HTTP/1.1（iteration-5 #591），API 请求不跟随重定向、不重试；面单下载用不带认证的独立客户端（连接 3 秒、读 10 秒、跟随重定向）。线格式由 `EasyPostWireParityTest` 对照迁移前录制的 `src/test/resources/easypost/wire-golden.txt` 锁定。
- 「先登记后购买、重试前先查已购」的前提：`findPurchased` 只有 404（或未购买）返回空，其余失败都抛异常，绝不能把故障当成「没买到」。
- 错误分类见 `shop-spi-logistics/CLAUDE.md`；测试模式事件只标 `testMode`，是否丢弃由平台按 `accept-test-events` 判断。
- 日志与异常消息不含请求体（收件人、地址、电话）；不打指标、不建线程。
- 危险品（platform-spi #936）：`EasyPostCodec.hazmat` 按 USPS 新取值申报（CLASS_9_NEW_LITHIUM_DEVICE / _INDIVIDUAL，退货 CLASS_9_USED_LITHIUM）；旧 PRIMARY_* / SECONDARY_* 只给 FedEx、DHL，USPS 不出价。面单成本含 `fees` 里的 InsuranceFee（#937）。

## 依赖
provided：shop-spi-logistics、bmf、spring-context、slf4j-api。私有（`privateArtifacts`，进 `lib/`）：jackson-databind / jackson-core（3.x）、jackson-annotations（2.x）、shop-plugin-kit（接入包公共库，#843）。测试：shop-spi-tck、testcontainers。

## 测试
- `EasyPostShippingProviderTckTest`（物流 TCK）
- `EasyPostShippingProviderMockTest`（由平台 `EasyPostMockAdapterTest` 迁来，对 easypost-mock 容器：比价、购买、重复购买、可预测失败、作废、轨迹、交接降级、面单下载）
- `EasyPostCodecTest`、`EasyPostSignatureTest`（随类迁来，样本与断言不变）、`EasyPostAddressVerificationTest`（由平台 `AddressVerifierTest` 的 EasyPost 部分迁来）
- `EasyPostWireParityTest`（与迁移前平台客户端的请求逐项相同）
- 从 zip 加载、经运行时调用：app 的 `LogisticsEasyPostIntegrationTest`、`LogisticsCircuitBreakerTest`、`AddressVerifierBreakerTest`、`LogisticsTimeoutTest`
