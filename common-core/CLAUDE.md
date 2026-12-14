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
- `common.model.PaymentLabels`：支付方式与卡品牌显示名（PayPal、American Express、Apple Pay…，未登记按首字母大写兜底），服务端拼支付摘要（订单 paymentBrief、确认邮件 Paid with）统一用它；与买家站 `lib/payment-methods.ts` 的 BRANDS 同一张表（UAT E8，变更 iteration-5 #752）
- `common.paytoken.PayTokenSigner`：签发与验签共用的签名实现（HMAC-SHA256，派生密钥 + 类型前缀，变更 #60），`PayTokenSignerTest` 守护固定算法；shop-common 装配为懒加载 Bean

## 规则
- 只依赖 JDK：maven-enforcer 禁止编译期与运行期出现 `org.springframework*`（含传递依赖）。
- 需要 Spring、Redis、JDBC、Jackson 的组件放 shop-common。
- PII 掩码防回退测试（`PiiMaskerTest`）只能加用例，不能删。

## 提示文案 I18N（变更 iteration-4 #230–#236，规划 docs/design-changes/i18n-plan.md）
- 资源 `src/main/resources/i18n/messages.properties`：英文默认 / 兜底（错误码以 code 为 key、`CODE.variant`、计价警告 `price.warning.CODE[.variant]`）；加语言只加 `messages_{locale}.properties`。MessageFormat 格式，撇号写 `''`
- `i18n.MessageText`（key + 字符串参数，参数不得含个人信息）、`i18n.DefaultMessages`（不依赖 Spring 读基础文件，构造时填英文兜底）
- `BizException`：`(ErrorCode, MessageText[, details])`、`messageKey()` / `messageArgs()` / `errorCode()`、`withDetails`；`(ErrorCode)` 或文案等于默认文案时隐式 key = 错误码，其他自定义文案无 key（接口层原样返回）
- 错误码枚举的 defaultMessage 与资源文件逐字一致（app `MessageResourceGuardTest`）；新增错误码两处同时加
- 测试 `BizExceptionTest`（隐式 / 显式 key、英文解析、withDetails）
- 第二阶段 Y 组（#271）：`BizException(ErrorCode, MessageText, Throwable)`（包装底层异常时保留 key）；资源末尾区块“第二阶段 Y 组”（payment / fulfillment / aftersale / cs / settlement / channel-* / web-admin / web-buyer）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #384、#386）
- `common.todo`：`TodoCountApi`（types / countTodo / requested）与 `TodoScope`（通知与统计 §8 统一待办计数；各模块实现、web-admin 聚合）
- `ObjectStorage.get(key, maxBytes)`（default 抛 Unsupported，S3 实现在 shop-common）：服务端读回小文件（发品上传图片、发券名单）

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #336）
- `common.csv.Csv`：RFC 4180 CSV 生成与防公式注入（与 report.domain.Csv 同一实现，供接口层导出复用）；测试 `csv/CsvTest`

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `common.crypto.SignedTokens`：短时签名令牌（主题 + 过期秒，HMAC-SHA256 截 16 字节，用途参与签名）；服务券动态核销码与查看凭证的二次验证令牌共用；测试 `crypto/SignedTokensTest`

## 迭代 5 切片 5B（变更 iteration-5 #32、#36）
- `ObjectStorage.delete(key)`（default 抛 Unsupported，S3 实现在 shop-common）：评价图片驳回、删除与隐私删除；`ErrorCodePrefix.REVIEW`（product）

## 迭代 6 切片 6A（变更 iteration-5 #120）
- `model/ServiceType` 从商品 api 下沉（deliveredByProvider、combinedVisit、onSite）；`FulfillmentType` 追加 SERVICE_APPOINTMENT（只用于服务 offer 与服务履约单，不作拆单维度）；资源文件追加切片 6A 段

## 功能收尾 C（变更 iteration-5 #350）
- `Capability`（能力枚举与位号，offer.cap_flags、ext_capability_bit 同一份）R3 起在 shop-spi-base `com.yuanyuan.spi.ext`；资源文件追加切片 C 段

## 小功能收尾 F2（变更 iteration-5 #500）
- 扩展点声明（`ExtensionPoint`、`Extension`、`ExtensionPointSpec`、`ExecutionPolicy`、`FailureMode`、`ExtensionMatch`、`Capability`）平台 SPI 计划 R3 已移到 shop-spi-base 的 `com.yuanyuan.spi.ext`，`TagContext` 并入 `BizContext`（组装用 `ExtFacts`）；本模块不再有 `common.ext`

## 中国站 C0-1（变更 cn-#3、cn-#19）
- `common.site.SiteIdentity`：本部署的站点身份（「站点.模式」，美国站 `vsmall.2c`、中国站 `vsshop.2c`），进程级只写一次（换值抛异常），由 shop-common 的环境后处理器按 `shop.biz.site-identity` 写入；未初始化（不经 Spring 的单元测试）取美国站。`self()` / `dropshipSelf()` / `inSite()`。**不要再写 `"self.vsmall.2c"` 之类字面量**，用它拼；测试 `site/SiteIdentityTest`

## 中国站 C0-2（变更 cn-#1、cn-#21）
- `Money` 接受两位小数的 ISO 4217 币种（`Money.supported`），零位 / 三位小数拒绝；混币种 plus / minus / compareTo 抛 IllegalArgumentException；`Money.of(String, Currency)`。`usd(...)` 与无参 `zero()` 只留给未迁移的模块与测试
- `common.site.SiteContext`：站点币种（`shop.site.currency`，缺省 USD），进程级只写一次，同 `SiteIdentity`；`currency()` / `currencyCode()`；测试 `site/SiteContextTest`
- `model.CardMinimum` 仍只对 USD 生效（按币种配置在 C3-1）

## 中国站 C0-4（变更 cn-#2、cn-#23）
- `SiteContext.businessZone()`：业务日时区（`shop.site.business-zone`，缺省 America/Los_Angeles），`initializeBusinessZone` 进程级只写一次；`DEFAULT_BUSINESS_ZONE` 是唯一允许写字面量 "America/Los_Angeles" 的地方（semgrep `business-zone-explicit` 排除本文件）；测试 `site/SiteContextTest`

## 中国站 C0-5（变更 cn-#24）
- `site.SiteContext` 加站点国家：`initializeCountry`（只收 US / CN，只写一次）、`country()`（缺省 US）、`chinaSite()`
- `unit.Units`：克 ↔ 盎司 / 磅、厘米 ↔ 英寸（HALF_UP，null 透传）；库里保持英制，中国站边界换算一律用它。测试 `UnitsTest`（已知值与往返）
- 文案 key `user.address.cn.*`（country、receiverName、phone、line1、postalCode、region）

## 中国站 C1-1（变更 cn-#25）
- `ErrorCategory.MISDIRECTED(421)`、`CommonError.COMMON_SITE_HOST_UNKNOWN`

## 中国站 C2-2（变更 cn-#28）
- `ErrorCategory.UPGRADE_REQUIRED`（426）、`CommonError.COMMON_CLIENT_UPGRADE_REQUIRED`；文案 key `COMMON_CLIENT_UPGRADE_REQUIRED`、`AUTH_WECHAT_ALREADY_BOUND`、`AUTH_WECHAT_FAILED`（en 与 zh_CN）

## 中国站 C3-1a（变更 cn-#29）
- `model.CardMinimum` 按币种查表（`of(Currency)`、`below` 按金额自己的币种；只有 USD 0.50），测试 `CardMinimumTest`

## 内网地址判定（变更 iteration-5 #1004）
- `com.yuanyuan.common.net.PrivateAddresses`：`isPrivate(InetAddress)`、`resolvesToPrivate(host)`（解析失败按内网）；服务端按外部链接发请求前用（发品抓图 `SafeImageFetcher`、发布预热 `PrewarmService`）。测试 `net/PrivateAddressesTest`
