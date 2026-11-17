# spi/test-plugins — SPI 运行时的测试包

> 计划 `docs/plans/platform-spi-master.md` R1；设计变更 `docs/design-changes/platform-spi.md` #209。

只给 app 的 `SpiRuntimeIsolationIntegrationTest` 用，不进镜像、不进平台 classpath（app 以 `type=pom`、排除全部传递依赖的 test 依赖排定构建顺序，测试把 `plugin-*/target/plugin/test-*` 拷到临时的 `SHOP_PLUGINS_DIR`）。

| 模块 | 包 code | 内容 |
|---|---|---|
| `test-contract`（shop-spi-test-contract） | — | 测试契约 `com.yuanyuan.spi.testkit.EchoProvider`（`@SpiOperation` 超时 200 毫秒的 `sleep`、经熔断的 `echo`、`probe`、`libraryVersion`）与扩展点 `GreetingExt`；在共享白名单内 |
| `plugin-alpha` | test-alpha | 提供方 alpha（java-semver 0.9.0）；`vsmall.2c` 的 `GreetingExt` 实现（bmf 子容器） |
| `plugin-beta` | test-beta | 提供方 beta（java-semver 0.10.2） |
| `plugin-slow` | test-slow | 提供方 slow（真睡眠，验证超时与熔断） |
| `plugin-broken` | test-broken | 初始化抛异常的非关键包 |

规则：契约、bmf、Spring、SLF4J 一律 `provided`；第三方库要进 `lib/` 须列在打包插件的 `privateArtifacts`。java-semver 只在这里用。
