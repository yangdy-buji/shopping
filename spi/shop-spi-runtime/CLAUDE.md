# shop-spi-runtime — 商业能力 SPI 运行时

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“三种包 · 场景包”“SPI 调用规范”“第一层 / 第二层”“生命周期”“配置”；计划 `docs/plans/platform-spi-master.md` R1（含总控补充）、R3、R4、`docs/plans/platform-spi-wave5.md` W5-2、W5-3；设计变更 `docs/design-changes/platform-spi.md` #200–#212、#250–#259、#260–#268。

## 职责
平台代码使用商业能力 SPI 的唯一入口：从包目录加载包、按业务身份与配置路由、超时 / 并发上限 / 熔断 / 异常边界、凭证与令牌、指标与健康检查。基于 bmf 1.2.0（`com.yuanyuan:bmf`、`bmf-plugin-manager`，运行时不带第三方库）。不是 Modulith 应用模块（包 `com.yuanyuan.spi.runtime`，被 `@SpringBootApplication` 扫描到 `SpiRuntimeConfiguration`）。只有平台依赖本模块，业务包不依赖它。

## 对外
- `SpiInvoker`（Spring bean）
  - `provider(契约, BizContext)` → `ProviderCall`：`.byCode(code)`、`.connection(id)`、`.call((p, ctx) -> …)` / `.call(p -> …)`、`.execute(…)`（返回 `ProviderResult(providerCode, connectionId, value)`，用于落单）、`.firstAccepted(…)`（按绑定顺序换下一家，`UNKNOWN_OUTCOME` 立即抛出）。回调里的 `p` 是代理：每个契约方法（含端口方法）单独经防护；端口取值（无参、返回 `com.yuanyuan.spi.*` 下的接口或其 Optional）直接返回端口代理。
  - `ext(扩展点接口, BizContext)` → `ExtCall`：`.first`、`.all`、`.firstNonNull`，回调类型是 bmf 的 `SpiCallback`，**写成调用处直接的 lambda**（方法按回调类与扩展点探测并缓存）。实现类继承 bmf `BizExt` 并实现扩展点接口；平台默认包（未声明身份）须覆盖 `isSupport` 返回 true。
  - `isAccepting(契约, code, 连接 id[, 熔断分组])`：熔断只读状态；`registerBreaker(…)`：启动时提前建熔断与指标（M5，platform-spi #856）；`packages()`：包状态；`recentCalls(包)`：本实例近一小时调用量、失败数（不含业务拒绝）与最近一次失败；`effectiveConfig(身份)`：合并后的配置逐项来源（`EffectiveConfig`）；`configuredIdentities()`（R6，platform-spi #273、#274）。
  - `forExtensions(平台业务包)`：只跑业务扩展的调用器（`ExtensionExecutor.of` 用）；`extensionTimeout(操作, 声明毫秒, 是否在调用线程)`：业务扩展点的超时登记（配置 `shop.spi.timeout-ms` 优先）。
- 扩展点门面（平台 SPI 计划 R3，变更 platform-spi #250–#262，包 `com.yuanyuan.spi.runtime.ext`）：
  - `ExtensionExecutor`（Spring bean，类名与 `first` / `all` / `reduce` / `referencedCodes` / `registeredPoints` 保留，参数由 `TagContext` 改为 `BizContext`）：每次调用经 `SpiInvoker.ext(扩展点, biz)`（`ExtCall#traces`，方法由门面给出，不探测回调）；匹配、顺序（priority → 平台先于 `seller:` → 类名）、取第一个 / 全部 / 归并、拒绝 / 跳过的口径与 R3 前相同；超时按失败策略处理（拒绝抛 `UNKNOWN_OUTCOME`、跳过当作没有结果）。原指标 `shop.extension.calls{point, impl, match, outcome}`、`shop.extension.duration` 保留一个版本。`of(...)`：单测与纯函数入口（内部 `SpiInvoker.forExtensions`）。
  - `PlatformDefaultPackage`（Spring bean，bmf 业务包名 `platform`，挂根身份 `2c`）：平台模块里的扩展实现（Spring bean）收成一个业务包，第一次用到时收集并校验（启动校验同 R3 前，另要求继承 `PlatformExtension`）。不设并发上限（`maxConcurrentPerPlugin.platform=0`）。
  - `PlatformExtension extends BizExt`：平台实现的基类，把 `@Extension` 翻译成 bmf 的匹配（按原请求 `BizContext` 判定）、顺序（`priority × 2 + 是否带商家条件`）与出错是否中断；这些方法是 `final`（实现类被 CGLIB 代理时在代理对象上执行）。
  - 执行线程：`@ExtensionPointSpec(inTransaction = true)`（缺省）在调用线程上执行（`ShopInvocationGuard#callerThread`：bmf 超时置 0，返回后耗时超过声明即 `TIMEOUT`），看得到调用方事务；`false` 在虚拟线程上执行、超时即中断。
  - 日志：`observe.BmfNoRunnersLogFilter`（logback TurboFilter，app 的 logback-spring.xml 登记）去掉 bmf 对每次未命中调用打的「No Runners found」WARN；app 把 `BMF.SPI_MATCH_LOGGER` 设为 ERROR。
  - `SpiBizInstance#getParent` 保留原请求的 `BizContext`（bmf 沿身份链查找时挂在父身份上的实现按原请求判定）。业务扩展的匹配看属性，属性不在 bmf 选择缓存键里——平台默认实现的 `test` 只在 `SpiBizInstance` 上为真，bmf 回落时构造的无场景副本不命中。
  - 提供方绑定沿身份链取第一个仍有可用提供方的那一级（包停用后改走父身份的绑定；`byCode` 不回落，platform-spi #271）。
- `plugin.SpiPackageStates`（SmartLifecycle）：按 sys_config `spi.packages.disabled` 启停本实例的包，启动时一次、之后每 `shop.spi.state-sync-interval`（缺省 15 秒）一次；`reconcile()` 供后台提交后立即对齐（R6，platform-spi #272）。
- 场景包（平台 SPI 计划 R4，变更 platform-spi #260–#268，包 `com.yuanyuan.spi.runtime.ext`）：
  - `SpiPackages` 加载 `plugin.type=scene` 的包时经 `ScenePackages.read` 读出唯一的 `ScenePlugin`（shop-spi-scene）与 `SceneExtension` 实现并做结构校验，不合格的包 FAILED（其他类型的包带 `ScenePlugin` 也 FAILED）；`SpiPackages.scenes()`。
  - `SceneSettings`：`shop.biz.identities.<身份>.scenes`（读 `BizConfigSource.load()` 每个身份自己那一层，从根到当前身份逐级叠加，`-<场景>` 停用；不是合并后的视图——合并时列表整体替换会把 `[-gift]` 变成「只剩空」）与 `shop.spi.scene-order.<扩展点简名或全名>`。
  - `ScenePackages`（Spring bean）：每个场景包一个挂在根身份上的运行时业务包 `MountedScene`（名字 = 包 code，类加载器 = 包的加载器）加进业务扩展调用器的业务包来源；绑定每个实现（选中 = 包 ACTIVE && 场景在原请求身份上启用 && 识别规则任一成立 && `@Extension` 条件；序号在平台默认实现之前，`ExtensionOrdering`）。启动校验：配置引用的场景都有已加载的包、场景编码不重复、「取第一个」扩展点上同一身份同时启用的两个场景包须在 `scene-order` 都列出——否则启动失败并指出哪两个。场景包不设并发上限（同平台默认包）。
  - `ExtensionExecutor.of(平台实现, ScenePackages.of(SceneSettings.of(…), List.of(new XxxScene()…)))`：单测入口（不经包目录）；原指标 `shop.extension.*` 对场景实现照记。
- 失败一律 `SpiException`（`SpiExceptions`）：超时 → `UNKNOWN_OUTCOME`；熔断打开 / 并发上限 → `SpiException.notSent`（`RETRYABLE` + `notSent()`）；包抛的 `SpiException` 原样；提供方的其他异常与 `Error` → `UNKNOWN_OUTCOME`；业务扩展的运行时异常原样（失败策略由 R3 的扩展点声明处理）。没有绑定 / 包不可用 → `UNSUPPORTED`；连接不存在或不属于该提供方 → `INVALID_REQUEST`。
- 指标：`shop.spi.calls{spi, plugin, biz, outcome}`、`shop.spi.duration{…}`（spi = 契约或扩展点简名，plugin = 包 code，outcome = success / timeout / rejected / 异常分类小写 / failed）；熔断沿用 `shop.channel.breaker.state{channel}`、`shop.channel.breaker.rejected{channel}`，熔断名 `<包 code>[-<分组>][@<非默认连接>]`。
- 健康检查 `spiPlugins`：每个包的状态、版本、类型、是否关键、提供方、最近错误；关键包不是 ACTIVE 时 DOWN。

## 内部组成
- `plugin.SpiPackages`：扫描 `shop.spi.plugins-dir`（`SHOP_PLUGINS_DIR`，缺省 `/app/plugins`）下的包目录与 zip，经 bmf `DefaultPluginManager`（自己构造：启用、HTTP 关闭、自己优先、共享白名单 `SpiRuntimeProperties.SHARED_PACKAGES` = `com.yuanyuan.spi`、`com.yuanyuan.common.Money`、`com.yuanyuan.common.Quantity`、`com.yuanyuan.common.model`）安装到工作目录后启用；ServiceLoader 发现 `CapabilityProvider`（只认包自己加载的类），校验 `plugin.spiRequires` 契约版本范围与同契约 code 唯一；任一步失败（含 `Error`）只标该包 FAILED，`plugin.critical=true` 的包失败时整体抛错，应用起不来。`disable(code)` / `enable(code)`（R6：只动 ACTIVE ↔ DISABLED，重新启用用已安装的同一版本重新加载并重新发现提供方）。
- `guard.ShopInvocationGuard extends DefaultInvocationGuard`：熔断（`ChannelCircuitBreaker`，按名字缓存、用到才建，配置 `shop.channel.breaker.<名字>.*`）、调用期间一律切换线程上下文类加载器、把调用方 MDC 带进调用并加 `bizCode`、`spiPlugin`；提供方的并发上限按「包 @ 连接」计。
- `config.SpringBizConfigSource`（`shop.biz.identities`，带点号的身份编码写 `"[vsmall.2c]"` 或嵌套均可）+ `BizConfigRegistry(source, () -> DOMAIN)`；`config.SpiConnections`（`shop.biz.connections`、`shop.biz.default-connections`）。
- `credential.CredentialRefs`（`env:A|B`、`secret:<路径>` → 环境变量 `SHOP_SECRET_<路径大写>`）、`RefCredentialAccessor`、`InMemoryTokenCache`（按包与连接隔离、提前刷新、单飞）。
- bmf 开关：调用器实例参数与防护共用（`SpiRuntimeConfiguration.invokerParameters`），进程级只设 `bizCodeHierarchy=domain`、`pluginLoadIsolation=true`；`scriptEnabled`、`useTransmittableThreadLocal` 不配。

## 依赖
shop-spi-base、shop-spi-scene（R4）、shop-common（`ChannelCircuitBreaker`、Micrometer）、bmf 1.2.0、bmf-plugin-manager 1.2.0、spring-boot-health。

## 测试
- R4：`ext/ScenePackagesTest`（根身份挂载、识别、按身份停用与重新启用、场景先于平台、冲突校验正反、声明先后决定胜者、未加载的场景启动失败、包停用后不再选中）、`plugin/SpiPackagesTest#scenePackagesAreReadFromTheirOwnClassLoaderAndMountedByConfiguration`、`#scenePluginsOnlyInScenePackagesAndScenePackagesNeedOne`；夹具 `fixture/Scenes`、`PickOneExt`、`NoteExt`。
- R3：`observe/BmfNoRunnersLogFilterTest`、`ext/ExtensionExecutorTest`（从 common 搬来，断言未改）、`ext/ExtensionExecutorRuntimeTest`（超时按失败策略、执行线程、`biz:` 条件、根身份之外不命中、Spring 装配与两套指标、业务包优先）。
`SpringBizConfigSourceTest`、`SpiConnectionsTest`、`CredentialRefsTest`、`InMemoryTokenCacheTest`、`ShopInvocationGuardTest`、`SpiPackagesTest`（用 `fixture.TestPackages` 现场编译打包）、`SpiInvokerTest`（`ApplicationContextRunner` 装配全套）；app 的 `SpiRuntimeIsolationIntegrationTest` 用 `spi/test-plugins` 的四个包与模板包覆盖 R1 验收（R2 起以包的 zip 制品接入，解压到 `app/target/test-plugins`）。包的工程与镜像见 `plugins/CLAUDE.md`、`docs/runbook/spi-plugins.md`。

## 规则
- 不在这里放任何业务规则；包与平台之间只传契约类型与 JDK 类型。
- `plugin.ContractVersions` 的范围写法与 `shop-spi-tck` 的 `VersionRanges` 同口径（TCK 不依赖运行时，各有一份，platform-spi #233）：改一处须同步另一处。共享白名单改动时同步 TCK `PackageChecks` 的允许清单。
- 新契约用到 `com.yuanyuan.common` 下别的值对象时，按类加进 `SHARED_PACKAGES`，不放行整个 `com.yuanyuan.common`。
- 不要把 `ShopInvocationGuard`、`BusinessPluginSelector` 的实现注册成 Spring bean（bmf 内部扩展点实现了 InitializingBean）。
