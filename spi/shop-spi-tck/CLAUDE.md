# shop-spi-tck — 包的契约测试（TCK）

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“能力提供方的统一外形”“版本与兼容”“打包与依赖方向”；计划 `docs/plans/platform-spi-master.md` R5；设计变更 `docs/design-changes/platform-spi.md` #230–#238。

## 职责
每个包（`plugins/`、R4 起的 `scenes/`、`spi/test-plugins/`）必须继承并通过的契约测试，以及包模块依赖方向的 Enforcer 规则的违规证明。只给包的测试用：不进平台 classpath，不依赖 `shop-spi-runtime` 与任何平台模块（包对本模块只能是 test 范围，Enforcer 拦）。

## 对外
- `PackageTck`（JUnit 5 基类）：包模块写一个以 `TckTest` 结尾的子类。8 项检查：清单（code、版本、类型 connector / biz / scene、契约范围写法、`plugin.jar`）、服务登记（类存在、实现了接口、无参构造能实例化）、恰好一个 `BusinessPlugin` 且名字等于包 code、类都在一个包根 `com.yuanyuan.plugin|scene|testplugin.<名>` 下、类只用 JDK / 第三方库 / 契约（`com.yuanyuan.spi`，`.runtime`、`.tck` 除外）/ `Money` / `Quantity` / `com.yuanyuan.common.model` / bmf / 自己包根（ArchUnit）、描述可取且稳定且同契约下 code 唯一、契约版本（实现的契约必须在 `spiRequires` 声明范围，契约版本与描述的 `contractVersion` 在范围内、主版本相同、不高于编译所用的契约）、能力声明与端口一致。
  - 覆盖 `contractSpecs()` 交出所实现契约的 `ContractSpec`；`loadPackage()` 可换数据源（缺省按系统属性读产物）。
- `ContractSpec`：一个契约的能力全集与「能力 → 端口」对应，`ContractSpec.of(契约).port(名, 取值方法, 能力…).capability(不对应端口的能力…).build()`。由契约的 TCK 声明（建议每个契约在本模块 `com.yuanyuan.spi.tck.<能力>` 下放一个 `<契约>Tck extends PackageTck`，覆盖 `contractSpecs()` 并加该契约的行为用例），契约本身不带。
- `PackageChecks`：各项检查的纯函数（返回违规说明），`PackageUnderTest`：被测包（清单、类、按本模块 `META-INF/services` 实例化的提供方与 `BusinessPlugin`），`VersionRanges`：Maven 写法的契约版本范围（与运行时 `ContractVersions` 同口径，改一处同步另一处）。

## 怎么跑起来
`plugins/pom.xml` 的 profile `bmf-plugin-package`（以包里有 `META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin` 激活）：以 test 范围加入本模块；`default-test` 排除 `*TckTest`；`plugin-tck` 执行（integration-test，package 之后）只跑 `*TckTest`（POM 里显式 `test`，命令行 `-Dtest` 不影响），系统属性 `shop.tck.package-dir=target/plugin/<code>-<版本>`、`shop.tck.classes-dir=target/classes`，`failIfNoTests`：包没有 `*TckTest` 构建失败。报告 `target/surefire-reports-tck/`。

## 各契约的 TCK
- 场景包 `com.yuanyuan.spi.tck.scene.ScenePackageTck`（R4，platform-spi #266）：在 `PackageTck` 之外校验 `plugin.type=scene`、唯一的 `BusinessPlugin` 是 `ScenePlugin`（场景编码合法、识别规则非空可解析、不声明业务身份）、bmf 实例化出的实现数等于声明、实现继承 `SceneExtension` 且未自行绑定、带 `@Extension`、扩展点是 `com.yuanyuan.spi` 下带 `@ExtensionPointSpec` 的接口、priority 在 [0, 32768)、同扩展点 match + priority 不重复、识别规则与实现引用的 `plat.*` code 都在 `db/migration` 预置（主仓库外构建时跳过）。
- 支付 `com.yuanyuan.spi.tck.payment.PaymentProviderTck`（M5，platform-spi #843）：`SPEC`（能力 → 端口）与行为用例（幂等键、错误分类、业务拒绝不抛、webhook 错签名、health 跟凭证、模型 toString）；包测试交出连接参数、凭证、幂等头名、按场景应答的「渠道」（`RecordingHttpServer`）与错签名 webhook，`TckCallContexts` 造 `CallContext`。
- 货源 `com.yuanyuan.spi.tck.supply.SupplierProviderTck`（S2，platform-spi #310–#312）：`SPEC`（只有目录、库存、运费、索赔四个双向端口，其余能力不对应端口）加 `SupplyProfileValidator`；行为用例：续传到 AwaitingPayment / Accepted、同一采购单号只一单、get / getBatch、未知单号查无、结果未知（已建单 / 未建单）后的反查与重提、没声明的可选操作 UNSUPPORTED、付款幂等、429 / 5xx / 鉴权的分类、webhook 验签与解析稳定、错签名、`AdapterState` 超 4 KB、`ShipTo` 掩码、health。包测试交出 `sampleLines()`，可选 `settings()`、`credentials()`、`faultSettings(Fault)`（做不到返回空 → 该用例 skipped，结束时打印清单）、`externalProgress(req, state)`（人工录入等外部进展）、`signedWebhook()` / `badlySignedWebhook()`。参照实现 `spi/test-plugins/plugin-supply-memory`（无跳过）。

- 税务 `com.yuanyuan.spi.tck.tax.TaxEngineProviderTck`（M4，platform-spi #820–#829）：`SPEC`（CALCULATE ↔ 计算端口，COMMIT / REVERSE_* ↔ 交易端口）与行为用例（一次计算一个发货地、行税覆盖请求行且同一币种、写操作带平台幂等键且重复调用结果相同、网络错误 / 超时 / 429 / 5xx / 401 的分类、响应不一致与地址无效、health 跟凭证且不访问外部）；包测试交出连接参数、凭证、幂等头名与按场景应答的「引擎」。录制服务器 `TaxStubServer`（设了线程池，支持「直接断开」与「延迟应答」，超时用例不会被单线程分发卡住）；`callContext(凭证, 参数)` 造上下文。
- 物流 `com.yuanyuan.spi.tck.logistics.ShippingProviderTck`（M3，platform-spi #872）：`SPEC`（RATE ↔ 比价，LABEL / RETURN_LABEL / VOID ↔ 面单，TRACKING ↔ 轨迹，HANDOVER ↔ 交接，ADDRESS ↔ 地址校验，TRACKING_PUSH 不对应端口）与行为用例（购买被拒 402 / 地址 422 / 其他 422 是结果、超时与 5xx 是 UNKNOWN_OUTCOME、买到后能查回、查已购只有 404 为空且故障必抛、地址校验 400 / 404 / 422 是 INVALID_REQUEST 而 401 / 429 / 5xx 计入熔断的分类、webhook 错签名与未配置密钥、health 跟凭证）；录制服务器沿用 `TaxStubServer`。

- 消息 `com.yuanyuan.spi.tck.messaging.MessagingProviderTck`（M1，platform-spi #861）：`SPEC`（EMAIL / EMAIL_HTML / EMAIL_HEADERS ↔ 邮件端口，SMS ↔ 短信端口）与行为用例（受理带消息 id、终态拒绝返回 `Rejected` 不抛且不含地址、4xx / 不可达 RETRYABLE、鉴权失败 AUTH_FAILED、异常消息与 toString 不含地址正文、health 跟参数且不连接供应商）；包测试交出连接参数、凭证并实现 `simulate(Scenario)`。脚本化 SMTP `SmtpStubServer`（线程池处理连接，可慢应答、可停可起、可要求鉴权，记 MAIL / RCPT / DATA 原文，线格式对比也用它）。
- 客服工具 `com.yuanyuan.spi.tck.support.SupportToolProviderTck`（M2，platform-spi #881）：`SPEC`（WEBHOOK / SIDEBAR ↔ webhook 端口，TICKET_* / CONVERSATION_DELETE ↔ 工单端口，EXTERNAL_CALLS 不对应端口）与行为用例（标准化与未知类型、篡改与缺头、超窗、密钥为空或没配、超长字段、非 JSON、侧栏、桩的工单端口不访问外部、health 跟凭证）；包测试按自己的格式与签名方式交出样本（`Sample`）与侧栏请求；上下文时钟固定在 `NOW`。

- AI 模型 `com.yuanyuan.spi.tck.ai.AiModelProviderTck`（N1，platform-spi #501）：`SPEC`（BATCH ↔ 批量端口，STRUCTURED_OUTPUT、PROMPT_CACHE 不对应端口）与行为用例（补全带实际模型、正文与用量；结构化输出请求带 schema；系统提示只在要求时带缓存标记；拒答是结果不抛；429 带 retry-after、500 / 过载、401、400、网络错误、读超时的分类；异常消息不含提示词；批量结果乱序时按 customId 对应；health 跟凭证且不访问外部）。包测试交出连接参数、凭证、按场景应答（`respond(Request, Scenario)`）与「缓存标记」判定；录制服务器复用 `tax.TaxStubServer`（N1 起应答可带响应头 `withHeader`）。

- 分析服务 `com.yuanyuan.spi.tck.analytics.AnalyticsSinkProviderTck`（K2，platform-spi #430）：`SPEC`（FUNNEL_QUERY ↔ 漏斗端口，BATCH_CAPTURE、IDENTIFY 不对应端口）与行为用例（必须声明 BATCH_CAPTURE、一批一次请求带全部事件 id、空批不发、超过 500 抛 INVALID_REQUEST 不发请求、明确拒收是 `Rejected`、429 带 retry-after / 500 / 断开 / 读超时 / 401 的分类、异常消息不含属性值与访客标识、漏斗按步骤顺序返回人数及其错误分类、health 跟凭证且不访问外部）；包测试交出连接参数、凭证、按场景应答（`respond(Request, Scenario)`）与「从请求里取事件 id」；录制服务器复用 `tax.TaxStubServer`，上下文复用 `ai.AiModelProviderTck.callContext`。

- 热度来源 `com.yuanyuan.spi.tck.trend`（X1，platform-spi #601）：行为用例写成 JUnit 5 接口 `TrendSourceBehaviorTck`（`default @Test`：声明自洽、dedupKey 稳定且一次内唯一、分页在声明上限内结束、每次外部调用前申请预算且额度不足不发请求、metricType / 类别 / 地区在声明范围、证据 https 且不含个人信息、导入解析幂等、验证关键词上限、429 / 5xx / 401 分类、health 不访问外部），实现方交出 `trendProvider()`、`trendContext(budget)`、`simulate(Scenario)`（做不到返回 false → 跳过）、`externalRequests()`、可选 `samplePayload()`；`TrendSourceProviderTck extends PackageTck implements` 它（`SPEC`：DISCOVER / VERIFY / TIME_SERIES / INBOUND ↔ 端口，PRODUCT_HINTS 不对应端口；`callContext(凭证, 参数, 预算)`）。平台默认提供方（selection 内置，没有包产物）的测试直接实现接口。计数预算替身 `CountingBudget`。参照实现 `spi/test-plugins/plugin-trend-memory`。
- AI TCK 契约 1.1（X1-1，platform-spi #602）：`SPEC` 加 SERVER_TOOLS（不对应端口），场景 `WEB_SEARCH` 与用例「服务端工具与次数上限发出、结果带引用与搜索次数」「不带工具的请求不发 web_search」。

## 依赖
shop-spi-base、shop-spi-payment、shop-spi-tax、shop-spi-messaging、shop-spi-supply、shop-spi-logistics、shop-spi-support、shop-spi-ai、shop-spi-analytics、shop-spi-trend、shop-spi-invoice、shop-spi-instant（各契约的 TCK）、shop-spi-scene（provided，场景包 TCK）、junit-jupiter-api、assertj-core、archunit（compile：基类在主代码里）；bmf、spring-context（provided，`BusinessPlugin` 要用）。

## 测试
- `PackageChecksTest`：合规夹具（`com.yuanyuan.plugin.tckgood`）全过，故意违规的夹具（`com.yuanyuan.plugin.tckbad.BadProviders`、`fixture.tck.Misplaced`、夹具契约 `com.yuanyuan.spi.tckfixture.FixtureProvider` 与 `FixtureSpecs`）每项都失败。
- `PackageUnderTestTest`：从产物目录读清单、只认本模块的服务登记、登记错误的三种情形。
- `VersionRangesTest`。
- `ContractDependencyRulesTest`（S2）：把 `spi/shop-spi-supply`、`-payment`、`-tax`、`-messaging` 等（参数表，K2 加 `-analytics`）的真实 POM 复制到 `target/it/contract-enforcer/` 改 relativePath 后嵌套 Maven 离线 validate：原样成功，加 `spring-context` 后 `spi-contract-pure` 让构建失败。新契约模块加进参数表。
- `supply.SupplySpecTest`：16 个能力都在规格里，端口只有四个。
- `PackageDependencyRulesTest`：把 `src/test/enforcer-fixtures/<名>/` 复制到 `target/it/enforcer/<名>/`（同深度，relativePath 指向 `plugins/pom.xml`）后用仓库根 `mvnw -o validate` 跑：`allowed` 成功；`platform-common`、`platform-module`、`other-package`、`spi-runtime`、`tck-compile` 失败且日志里有 Enforcer 的提示与被禁坐标。夹具依赖的版本是不存在的 `0.0.0-r5-fixture`（缺 POM 只告警，Enforcer 按坐标判），不受本机仓库里别的分支装的快照影响；每个约 1 秒。

## 规则
- 新增检查项写进 `PackageChecks`（纯函数）并配违规夹具，再在 `PackageTck` 加一个断言方法；不改已有检查的口径前先评估对已有包的影响。
- 平台共享白名单（`SpiRuntimeProperties.SHARED_PACKAGES`）变了，同步 `PackageChecks` 的允许清单与 semgrep `spi-package-no-platform-reflection` 的正则。

- 社媒发布 `com.yuanyuan.spi.tck.publish.PublisherProviderTck`（G3，platform-spi #740 起）：`SPEC`（METRICS ↔ 指标端口、DELETE ↔ 删帖端口、ACCOUNT_LINK ↔ 授权端口，NATIVE_SCHEDULING、DRAFT_TO_INBOX、MULTI_PLATFORM 不对应端口）加 `PublishProfileValidator`；行为用例 `PublisherBehaviorTck`（同一幂等键只建一条、发出后能查到、内容被拒是 `Rejected`、429 带 retryAfter、5xx RETRYABLE、401 AUTH_FAILED、没连接 BUSINESS_REJECTED + ACCOUNT_NOT_LINKED、写请求读超时 UNKNOWN_OUTCOME、预算不足不发请求、异常不含凭证、声明的端口可用、health 不访问外部）。包测试实现 `simulate(Scenario)`、`publishContext(budget)`、`externalRequests()`、`createdPosts()`、`secret()`；录制服务器复用 `tax.TaxStubServer`，预算替身 `trend.CountingBudget`。参照实现 `spi/test-plugins/plugin-publish-memory`（无跳过）。

- 短信（中国站 C2-1，cn-#27）：`MessagingProviderTck` 加 `smsDeclaredHasItsPortAndIsAccepted`、`smsTerminalRejectionIsReturnedAndHidesThePhone`、`smsTemporaryFailuresThrowRetryableWithoutThePhone`（只对声明了 SMS 能力的包生效）；`assertNoPersonalData` 也查手机号与验证码

## 中国站 C3-1b（变更 cn-#30）
- `PaymentProviderTck` 加钩子：`idempotencyKey(Request)`（缺省读 `idempotencyHeader()`；幂等键在请求体里的渠道覆盖）、`hasConfirmStep()`（缺省 true；没有服务端确认的渠道返回 false，基类不查确认的幂等键，业务拒绝改查查询结果为 FAILED 且带失败码）；声明 WECHAT_PAY / ALIPAY 时也检查建单带 txnNo。夹具币种由包覆盖 `createRequest()` / `refundRequest()`。

## 中国站 C3-2（变更 cn-#32）
- `PaymentProviderTck` 再加三个钩子（缺省保持原检查）：`createCallsChannel()`（false 时查建单不访问渠道、前端动作带 txnNo）、`unknownPaymentIsAwaiting()`（true 时 NOT_FOUND 下查询为 REQUIRES_PAYMENT_METHOD）、`reportsDeclines()`（false 时不查业务拒绝）。支付宝包三个都改。

## 中国站 C3-3a（变更 cn-#33）
- `ShippingProviderTck` 加钩子（缺省保持原检查）：`sender()` / `recipient()`、`postageCurrency()`、`purchasesAreIdempotent()`（为真时查再买得同一运单号、查已购必须抛异常）；不声明 RATE 时购买不比价；webhook 测试另查 `parseAll`

## 中国站 C3-4b（变更 cn-#38）
- 电子发票 `com.yuanyuan.spi.tck.invoice.InvoiceProviderTck`：`SPEC`（ISSUE / QUERY ↔ 开票端口，RED ↔ 红冲端口，CALLBACK ↔ 回调端口，SPECIAL 不对应端口）与行为用例（ISSUE、QUERY 必须声明；开票受理带请求号、行税额照传不重算；服务商报请求号重复时按请求号查到原流水号仍是受理；查询的开具 / 开具中 / 失败 / 查无；拒开是 `Rejected` 且说明不含购方信息；5xx、断开 RETRYABLE，鉴权 AUTH_FAILED，开票读超时 UNKNOWN_OUTCOME，查询读超时 RETRYABLE；声明 RED 时红冲受理；health 跟凭证且不访问外部）。包测试交出连接参数、凭证、按场景应答（`respond(Request, Scenario)`）、`sentLineTaxAmounts(Request)`，可选 `isTokenRequest(Request)`（换 token 的请求不计入业务请求）；录制服务器复用 `tax.TaxStubServer`，上下文复用 `ai.AiModelProviderTck.callContext`。

## 同城即时配送（变更 cn-#170）
- `com.yuanyuan.spi.tck.instant.InstantProviderTck`：`SPEC`（QUOTE / ORDER / CANCEL ↔ 配送端口，CALLBACK ↔ 回调端口）与行为用例（逐家报价、被拒带原因、下单超时与 5xx 为 `UNKNOWN_OUTCOME`、取消与查单、推送验签与去重键不超过 64 位、异常说明不含个人信息）
