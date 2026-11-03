# shop-common-core — 纯 Java 公共值对象

> 规格：总纲 §11“表结构与接口的通用约定”；API 与鉴权规范 §3。

## 职责
不依赖任何框架的公共类型，供 shop-pricing-core、shop-events 与所有模块使用（后者经 shop-common 传递获得）。

## 内容（包名仍为 `com.yuanyuan.common`，与 shop-common 共用包名，避免改动引用）
- `com.yuanyuan.common`：`Money`、`Quantity`、`PageQuery` / `PageResult`、`CursorQuery` / `CursorPage`、`DomainEvent`、`BizException`、`ErrorCode` / `ErrorCategory` / `ErrorCodePrefix` / `CommonError`
- `common.pii`：`PiiMasker`、`@Pii` + `PiiRedactor`
- `common.config`：`SysConfig`、`FeatureFlags`、`FlagContext` 接口（实现在 platform-config）；`LegalVersions`（当前条款版本，读 sys_config site.legal.terms-version，注册与下单共用，review 跟进 D #204）
- `PageQuery`：size 上限 100，超过按 100 截断而非报错（review 跟进 D #205）
- `common.idempotency`：`IdempotencyStore`、`IdempotencyKey` 接口（Redis 实现在 shop-common）
- `common.paytoken`：`PayableToken`、`RiskTicket`、`PayerType`（交易签发、支付验签；`canonicalPayload()` 是签名规范化顺序，签发与验签共用，`PayTokenCanonicalTest` 守护；签名组件见下条）
- `common.model`：`FulfillmentType`（PHYSICAL / VOUCHER / CREDENTIAL）、`DeliveryBy`（PLATFORM / SELLER）；`parse` 忽略大小写、非法返回 empty（调用方抛自己的错误码），`orPhysical` / `orPlatform` / `DeliveryBy.fromModes` 收拢空值默认（代码质量 · 枚举化，变更 iteration-4 #210）
- `common.paytoken.PayTokenSigner`：签发与验签共用的签名实现（HMAC-SHA256，派生密钥 + 类型前缀，变更 #60），`PayTokenSignerTest` 守护固定算法；shop-common 装配为懒加载 Bean

## 规则
- 只依赖 JDK：maven-enforcer 禁止编译期与运行期出现 `org.springframework*`（含传递依赖）。
- 需要 Spring、Redis、JDBC、Jackson 的组件放 shop-common。
- PII 掩码防回退测试（`PiiMaskerTest`）只能加用例，不能删。
