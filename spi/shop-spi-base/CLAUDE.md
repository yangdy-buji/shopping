# shop-spi-base — 商业能力 SPI 公共契约

> 规格：工程与规范“商业能力 SPI 与业务身份规范”（`docs/design/01-总纲/16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）“业务身份规范”“SPI 定义规范”；计划 `docs/plans/platform-spi-master.md` A1。

## 职责
所有能力契约（`shop-spi-<能力>`）与平台共用的基础类型。纯 Java，不是 Modulith 应用模块（app 用 explicitly-annotated 检测）。

## 内容（包 `com.yuanyuan.spi`，变更 platform-spi #1–#3）
- 业务身份：`BizIdentity`（编码正则、≤ 64、`parent()` 去掉最左一段、`chain()` 自身到根、`isSameOrDescendantOf`）、`BizContext`（身份、场景、单据号、链路 id、属性；R3 加属性，`toString` 不打属性值）
- 提供方外形：`CapabilityProvider`（`descriptor()`、`health(CallContext)`）、`ProviderDescriptor`、`HealthStatus`、注解 `@SpiContract(capability, version)`
- 调用上下文：`CallContext`（8 个组件与规范页逐字一致）、`ConnectionRef`、`CredentialAccessor`、`TokenCache`（`Token.toString` 掩码）、`CallBudget`（`unlimited()`、`acquire` 不足抛 QUOTA_EXHAUSTED）、`Deadline`
- 错误分类：`SpiException`（`Kind` 九类，`reasonCode`、`retryAfter`，静态工厂 `unsupported(op)` 等）；消息只给运维看，不含凭证与个人信息，不用资源 key
- 契约共用模型（波次 5）：`Address(line1, line2, city, state, postalCode, country)`，`toString` 只打州与国家（M4 税先加，M3 物流复用，platform-spi #821）
- 运行时约定（R1，变更 platform-spi #200、#201）：方法级注解 `@SpiOperation(breaker, breakerGroup, timeoutMs)` 声明契约方法是否经运行时熔断与超时；`SpiException.notSent(message[, cause])` / `notSent()` 标记运行时在发出请求前就拒绝了（熔断打开、并发上限，分类 `RETRYABLE`）

## 业务扩展点（包 `com.yuanyuan.spi.ext`，平台 SPI 计划 R3，变更 platform-spi #250–#252）
从 common-core 的 `com.yuanyuan.common.ext` 搬来（放在共享白名单 `com.yuanyuan.spi` 下，包里的实现也能用）：`ExtensionPoint`、`@Extension(point, match, priority)`、`@ExtensionPointSpec(policy, onFailure, timeoutMs = 100, inTransaction = true)`、`ExecutionPolicy`、`FailureMode`、`ExtensionMatch`（新增 `biz:<身份>`：请求身份是它或子身份）、`Capability`。原 `TagContext` 并入 `BizContext`：`ExtFacts` 组装场景（`tag:`、`denied:`、`seller:`、`fulfillment:`）与属性（标签与扩展属性的取值，可能是买家自由文本，不进场景与日志），匹配口径与原 `TagContext` 相同。执行在 shop-spi-runtime（`ExtensionExecutor`）。
- 包可以实现的平台扩展点（平台 SPI 计划 R4，platform-spi #261）：场景包的实现类只能实现共享白名单下的接口，所以 `SplitRule`（`com.yuanyuan.spi.ext.trade`）、`PickInstructionExt`（`com.yuanyuan.spi.ext.fulfillment`）从 trade / fulfillment 搬到这里；其余扩展点仍在各自模块，要给包实现时照此搬。

## 依赖
只依赖 JDK 与 shop-common-core（Money、Quantity）。maven-enforcer `spi-base-pure`：compile / runtime / provided / system 范围只放行 `com.yuanyuan:shop-common-core`（含传递依赖）；测试范围不限。

## 规则
- 只放四类东西：接口、标准模型（record）、能力枚举、异常分类；不放实现、不依赖 Spring / 数据库 / JSON / 第三方 SDK。
- 小版本只加不改：新方法带默认实现，新字段有默认值。

## 测试
`BizIdentityTest`（chain、根、非法编码、64 字符边界）、`BizContextTest`；扩展点声明与匹配的测试在 shop-spi-runtime（`ExtensionExecutorTest#matchTerms` 等）、`CallContextTest`（配置拷贝、截止时间、凭证缺失、令牌掩码、预算）、`DescriptorAndHealthTest`、`SpiExceptionTest`（九类顺序与工厂、未发出标记）、`SpiOperationTest`。

## 中国站 C0-5（变更 cn-#24）
- `Address` 末尾加 `district`、`regionCode`（可空，美国站不填），原 6 参构造器保留；`toString` 仍只打州与国家；物流、税契约版本号不升。测试 `AddressTest`
