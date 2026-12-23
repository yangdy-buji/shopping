# spi/test-plugins — SPI 运行时的测试包

> 计划 `docs/plans/platform-spi-master.md` R1、R2；设计变更 `docs/design-changes/platform-spi.md` #212、#215。

只给 app 的 `SpiRuntimeIsolationIntegrationTest` 用，不进镜像、不进平台 classpath。与正式的包同一套打包（R2，platform-spi #213–#215）：父 POM 链到 `plugins/pom.xml`，包模块只设属性 `plugin.code`，产物 `target/plugin/<code>-<版本>/` 与挂成 `type=zip` 制品的 zip；app 以 test 范围、`type=zip`、排除全部传递依赖依赖它们，process-test-resources 解压到 `app/target/test-plugins` 作为测试的 `SHOP_PLUGINS_DIR`。`test-contract` 没有 `BusinessPlugin` 服务登记，不激活打包。

| 模块 | 包 code | 内容 |
|---|---|---|
| `test-contract`（shop-spi-test-contract） | — | 测试契约 `com.yuanyuan.spi.testkit.EchoProvider`（`@SpiOperation` 超时 200 毫秒的 `sleep`、经熔断的 `echo`、`probe`、`libraryVersion`）与扩展点 `GreetingExt`；在共享白名单内 |
| `plugin-alpha` | test-alpha | 提供方 alpha（java-semver 0.9.0）；`vsmall.2c` 的 `GreetingExt` 实现（bmf 子容器） |
| `plugin-beta` | test-beta | 提供方 beta（java-semver 0.10.2） |
| `plugin-slow` | test-slow | 提供方 slow（真睡眠，验证超时与熔断） |
| `plugin-broken` | test-broken | 初始化抛异常的非关键包 |
| `plugin-supply-memory` | test-supply-memory | 内存供应商 `memory`（货源契约 S2 的参照实现，`InMemorySupplierProviderTckTest extends SupplierProviderTck` 全过、无跳过）：下单、付款（预付余额与余额流水，契约 1.1 声明 `WALLET_STATEMENT`、`spiRequires` `[1.1,2.0)`，platform-spi #904）、库存、webhook，付款前可取消；按连接 id 在实例里记订单、库存、余额（测试替身，正式包无状态）。行为由连接参数控制：`stock.default` / `stock.<变体>`、`OOS-` 前缀变体恒拒单、`price.markup`、`auto-pay`、`wallet.balance`、故障 `fault` / `fault.<操作>`（RATE_LIMITED、SERVER_ERROR、AUTH_FAILED、UNKNOWN_BEFORE_CREATE、UNKNOWN_AFTER_CREATE）与 `fault.<操作>.times`、付款后续传故障 `fault.submitPaid`（NEEDS_ACTION / BUSINESS_REJECTED / ACCOUNT_SUSPENDED / REJECTED_OUT_OF_STOCK，只在订单经付款端口付过款后生效，iteration-5 #1042）；webhook 报文与签名见 `MemoryWebhooks` 的说明。S3 的集成测试按 `type=zip` 依赖它装进运行时（app 尚未依赖） |
| `plugin-trend-memory` | test-trend-memory | 内存热度来源 `memory`（热度来源契约 X1 的参照实现，`InMemoryTrendSourceTckTest extends TrendSourceProviderTck`，故障全可模拟）：模拟有授权合同的榜单数据服务商（LICENSED_VENDOR），DISCOVER 两条一页、TIME_SERIES 按天；连接参数 `subjects`（逗号分隔）与 `fault`（RATE_LIMITED / SERVER_ERROR / AUTH_FAILED）。app 以 `type=zip` 依赖、解压到 `target/payment-plugins`，`SelectionSignalIntegrationTest` 用它验「合同过期不调度」 |
| `plugin-publish-memory` | test-publish-memory | 内存发布提供方 `memory`（社媒发布契约 G3 的参照实现，`InMemoryPublisherTckTest extends PublisherProviderTck`，场景全可模拟、无跳过）：覆盖 PINTEREST、X，帖子按幂等键记在实例里；连接参数 `fault`（CONTENT_REJECTED / RATE_LIMITED / SERVER_ERROR / AUTH_FAILED / NOT_LINKED / READ_TIMEOUT）。app 不依赖（growth 的集成测试对 ayrshare-mock、zernio-mock） |

规则：契约、bmf、Spring、SLF4J 一律 `provided`；第三方库要进 `lib/` 须列在打包插件的 `privateArtifacts`。java-semver 只在这里用。

R5 起与正式包同受 `plugins/pom.xml` profile 里的门禁约束（Enforcer 依赖方向、TCK、semgrep，platform-spi #230–#237）：每个测试包有一个继承 `PackageTck` 的 `<名>PackageTckTest`（测试契约 `EchoProvider` 没有可选能力，不覆盖 `contractSpecs()`；test-supply-memory 继承货源 TCK）；test-broken 只在初始化时失败，TCK 不初始化包，照常通过。
