# shop-spi-scene — 场景包的公共外形

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“总览 · 三种包 · 场景包”；计划 `docs/plans/platform-spi-master.md` R4；设计变更 `docs/design-changes/platform-spi.md` #260–#268。

## 职责
场景包（`scenes/*`）与平台运行时之间共用的两个类，包 `com.yuanyuan.spi.scene`（共享白名单 `com.yuanyuan.spi` 下，运行时从平台加载）：
- `ScenePlugin extends BusinessPlugin`：场景包里唯一的 bmf 业务包声明（登记在 `META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin`），构造器给出包 code、场景编码、识别规则（匹配表达式列表，任一成立）与实现类（bmf `withSolution` 在包的类加载器里实例化）。`isSupport` 恒为 false：不按声明的身份被 bmf 直接选中，由运行时按配置挂载。
- `SceneExtension extends BizExt`：场景实现的基类。`test` / `getPriority` / `getCode` / `isVertical` / `getScenario` / `interruptOnError` 都是 final，读运行时经 `bind(Binding)` 交来的判定与序号；没有绑定时永不选中。

## 对外
被 `shop-spi-runtime`（编译依赖）与场景包（provided）、`shop-spi-tck`（provided，`ScenePackageTck`）使用。

## 依赖
shop-spi-base、bmf、spring-context（`BusinessPlugin` 引用 Spring 类型）。不依赖 shop-spi-runtime。

## 规则
- 不放业务规则；运行时侧（挂载、按身份启用、排序、冲突校验）在 `shop-spi-runtime` 的 `com.yuanyuan.spi.runtime.ext.ScenePackages` / `SceneSettings`。
- 包代码不要调用 `SceneExtension.bind`（TCK 校验构造后未绑定）。
