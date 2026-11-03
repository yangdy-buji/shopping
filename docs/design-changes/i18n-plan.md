# 提示文案 I18N 规划（用 code 代替写死的文案）

> 2026-11-02 起草。第一阶段（机制 + 计价警告）已实现，设计变更见 `iteration-4.md` “提示文案 I18N（#230–#239）”。
> 设计依据：总纲“多语言（一期仅英文、USD）”；API 与鉴权规范 §3（错误体 `{code, message, details}`，前端按 code 分支，message 是可直接展示的英文）。

## 1. 目标与原则

- 后端代码只给出 **文案 key + 参数**，文案写在资源文件；将来加语言**只加一个 properties 文件**（外加把 Locale 放进支持列表）。
- 错误体结构、HTTP 状态码、`code` 不变；一期 `message` 仍是同样的英文（来源从代码变成资源文件），按 `Accept-Language` 本地化。
- 前端继续按 `code` 分支，不解析 `message`。
- 文案参数不得含个人信息（邮箱、电话、地址、卡信息）；日志记 code 与 key，不记本地化后的文本。

## 2. 现状盘点（2026-11-03，main af9d2c78 + 本切片）

### 2.1 后端 BizException

统计口径：`src/main/**/*.java` 中的 `new BizException(`，第二个参数含字符串字面量（含拼接 / 三元）即算“字面量文案”。
统计脚本是一次性的，结果如下（任务说明中的“约 265 处”只统计了第二个参数是纯字面量的情况，本表把拼接和三元也算进去了）。

| 模块 | new BizException | 字面量文案 | 去重 (code, message) |
| --- | ---: | ---: | ---: |
| web-admin | 75 | 56 | 46 |
| product | 140 | 35 | 35 |
| inventory | 81 | 35 | 35 |
| web-buyer | 45 | 33 | 31 |
| fulfillment | 81 | 33 | 32 |
| aftersale | 64 | 31 | 28 |
| trade | 92 | 30 | 27 |
| settlement | 11 | 10 | 7 |
| promotion | 38 | 9 | 9 |
| user | 57 | 8 | 8 |
| search | 18 | 8 | 8 |
| channel-tax | 13 | 6 | 6 |
| cs | 21 | 5 | 5 |
| channel-open | 5 | 4 | 3 |
| payment | 58 | 4 | 4 |
| channel-logistics | 9 | 3 | 3 |
| web-open | 9 | 2 | 2 |
| merchant | 2 | 2 | 2 |
| channel-messaging | 2 | 1 | 1 |
| 其余（common、common-core、pricing-core、channel-payment、notification、report） | 25 | 0 | 0 |
| **合计** | **846** | **315** | **279** |

- 涉及 53 个错误码；其中 34 个码有不止一种字面量文案（第二阶段用 `CODE.variant` 区分）。
- 其余 531 处是 `new BizException(ErrorCode)` 或文案等于默认文案，已经自动按 code 走资源文件。
- 错误码枚举 22 个、279 个值，默认英文文案已全部抽到 `i18n/messages.properties`（以 code 为 key）。

### 2.2 其他后端用户可见文案（第一阶段未动）

| 位置 | 内容 | 第二阶段做法 |
| --- | --- | --- |
| trade `CheckoutApi.PriceChange`（CheckoutViews / CheckoutActionHandlers / CheckoutApplicationService） | 结算页变化提示（“Your items have been regrouped for shipping.” 等） | 与 PriceWarning 相同：record 追加 messageKey + args，web-buyer 组件树解析 |
| fulfillment `FreightQuote.undeliverableReason` | 自由英文，经 trade 原样转为 UNDELIVERABLE 警告（`PriceWarnings.literal`） | 履约改为返回原因码，trade 用 `price.warning.UNDELIVERABLE.<reason>` |
| trade `PurchaseLimitService.LineVerdict.message` | 购物车限购说明 | 购物车视图改用 limit / perCustomer（已加字段）+ key |
| `TRADE_SUBMIT_BLOCKED` 的 `details.reason` | 第一个阻断警告的英文 message | 接口层用 details 里的警告 key 解析（需在 details 带上 key 与 args） |
| common `GlobalExceptionHandler.handleValidation` 的字段 message | Bean Validation 注解默认消息 | Spring `LocalValidatorFactoryBean` 用同一 MessageSource，注解写 `{key}` |
| common `CsrfFilter` 写死的 JSON 错误体 | “Your session has expired…” | 过滤器里取 ShopMessages（过滤器早于 DispatcherServlet，Locale 需自行用 localeResolver 解析） |
| 各模块的 `invalid("...")` 等小工具方法（如 search `FloorContent`） | 包装 BizException 的字面量 | 同 BizException 迁移 |
| 邮件 / 短信 | 通知模板表已按 (template_code, channel, locale, version) 区分 | 见 §6 |

### 2.3 前端

| 应用 | 现状 | 粗略规模 |
| --- | --- | --- |
| buyer-web（Next.js App Router） | 英文硬编码在组件里；后端错误按 code 分支、展示 message | 约 460 处 JSX 文本 / 属性字面量 |
| admin-web（React + Vite + Ant Design） | 中文硬编码（运营后台）；Ant Design 未配置 locale 包 | 88 个文件，约 2600 处中文字符串片段 |

## 3. key 规范

| 场景 | key | 例 |
| --- | --- | --- |
| 错误默认文案 | 错误码本身 | `TRADE_PRICE_CHANGED` |
| 同一错误码的其他文案 | `CODE.variant`（variant 小驼峰，描述场景） | `COMMON_INVALID_ARGUMENT.malformed`、`COMMON_INVALID_ARGUMENT.pageRange` |
| 计价警告 | `price.warning.CODE[.variant]` | `price.warning.OUT_OF_STOCK.limited` |
| 不在任何枚举里的码 | 码本身 | `COMMON_METHOD_NOT_ALLOWED` |
| 第二阶段：结算变化提示 | `price.change.CODE[.variant]` | `price.change.GROUP_CHANGED` |
| 第二阶段：校验消息 | `validation.<约束>`（Bean Validation 插值 `{validation.size}`） | — |

格式：一律按 `java.text.MessageFormat` 处理（含无参数时）。**撇号写成 `''`**（`can''t`），参数用 `{0}`、`{1}`；参数在构造时转成字符串（数字不按 Locale 加千分位，JSON 往返稳定）。文件 UTF-8。

## 4. 机制（第一阶段已实现）

```
领域代码                         接口层（web-*）                            资源
BizException(ErrorCode[, MessageText])  ──►  GlobalExceptionHandler(BizException, Locale)
PriceWarnings.of(code, lineKey) / variant(code, lineKey, V_*, args)   CheckoutPageAssembler（PageContext.locale）   i18n/messages.properties（英文，默认/兜底）
        │ 构造时用 DefaultMessages 填英文兜底          │ ShopMessages.text(...)                     i18n/messages_{locale}.properties（以后加）
        ▼                                              ▼
 getMessage() / PriceWarning.message（英文）      错误体 message / 组件树 messages、blockReason
```

- 资源：`common-core/src/main/resources/i18n/messages.properties`（common-core 在所有模块的 classpath 上，纯 Java 代码也能取英文兜底）。
- `common-core`：`i18n.MessageText`（key + 参数）、`i18n.DefaultMessages`（不依赖 Spring 读基础文件）；`BizException` 追加 `messageKey()` / `messageArgs()` / `errorCode()`、构造器 `(ErrorCode, MessageText[, details])`、`withDetails(details)`。现有构造器全部保留：
  - `new BizException(ErrorCode)`，或显式文案恰好等于默认文案 → 隐式 key = 错误码；
  - 其他自定义文案 → 无 key，接口层原样返回（避免第二阶段之前被换成默认文案）；
  - 旧签名 `(String code, String message)` → 无 key。
- `common`：`i18n.I18nConfiguration`（自动配置）装配 `messageSource`（ResourceBundleMessageSource，UTF-8、不回退系统 Locale、始终 MessageFormat）与 `localeResolver`（AcceptHeaderLocaleResolver，支持列表 `shop.i18n.supported-locales`，默认只有 `en-US`，列表第一个为默认）；`i18n.ShopMessages` 做解析与回退。
- pricing-core：`PriceWarning` 追加 `messageKey`、`args`，`message` 仍在构造时填英文（Redis 里旧的结算结果只有 message，滚动发布期间旧代码也只认 message）。

### 4.1 Locale 解析与回退链

1. `Accept-Language` → `localeResolver` 在支持列表中选（语言 + 地区精确匹配，其次同语言无地区的条目）；不支持或没有请求头 → 列表第一个（`en-US`）。
2. 错误体 message：异常的 key（请求 Locale 文件 → 基础英文文件）→ 异常自带的英文 `getMessage()` → 以错误码为 key → `ErrorCode.defaultMessage()` → 通用文案 `COMMON_INTERNAL`。绝不返回空。
3. 计价警告：警告的 key（同上）→ 警告自带的英文 message → 通用文案。

### 4.2 守护

- app `MessageResourceGuardTest`：所有 ErrorCode 枚举值都有条目，且英文渲染结果与 `defaultMessage()` **逐字一致**（同时验证撇号转义）；代码中以字面量 / 常量写出的 key（`MessageText.of/variant`、`PriceWarnings.of/variant/keyed`、`PriceWarning.key`）都存在；每个计价警告码至少一条文案；语言文件的 key 都在基础文件里、占位符个数一致。
- `.semgrep/biz-message-literal.yml`（ERROR）：已迁移的路径（common-core、common、pricing-core、trade 计价步骤、`PriceWarnings`、`CheckoutViews`）禁止 `new BizException(…, "字面量")`、`new PriceWarning(…, "字面量", …)`、`PriceWarnings.literal(…, "字面量")`。
- 枚举默认文案的取舍：**枚举里的英文保留作兜底**（不改 22 个枚举文件，避开并行的枚举化切片），资源文件由脚本从枚举一次生成，由守护测试锁住一致；新增错误码时枚举与 properties 两处同时加（漏加 CI 失败并打印要补的行）。

## 5. 加一种语言的步骤（以简体中文为例）

1. 新建 `common-core/src/main/resources/i18n/messages_zh_CN.properties`（UTF-8），翻译需要的 key；缺的 key 自动回退英文。
2. 配置 `shop.i18n.supported-locales=en-US,zh-CN`（环境变量 `SHOP_I18N_SUPPORTED_LOCALES`）。
3. 前端在请求里带 `Accept-Language`（浏览器默认就带；buyer-web 的 SSR 请求需透传）。
4. 守护测试自动检查新文件的 key 与占位符。

测试资源 `common/src/test/resources/i18n/messages_fr.properties` 已证明这一步只需加文件 + 配置（`ShopMessagesTest`）。

## 6. 前端与通知模板（只规划，不实现）

### 6.1 buyer-web（Next.js）

- 采用 `next-intl`（App Router 原生支持服务端组件；ICU MessageFormat 与后端格式一致，撇号同样写 `''`）。
- 文案文件 `frontend/buyer-web/messages/en-US.json`，按页面命名空间分组（`checkout.*`、`cart.*`、`account.*`）；后端错误仍按 code 分支，展示用后端已本地化的 message，前端不重复维护错误文案。
- Locale 来源：一期不做 URL 前缀（避免 SEO 与重定向变化）；以 `Accept-Language` + 用户设置（Cookie `SHOP_LOCALE`）决定，SSR 调后端时透传 `Accept-Language`。
- 金额、日期用 `Intl.NumberFormat` / `Intl.DateTimeFormat`（已有 `api-client/src/money.ts`，加 locale 参数）；业务日仍按 America/Los_Angeles。
- 守护：ESLint `no-literal-string`（`eslint-plugin-i18next`）先以 warn 打开，迁移完成后改 error。

### 6.2 admin-web（React + Vite + Ant Design）

- 运营后台一期只有中文使用者，**优先级最低**；如需英文界面：`react-i18next` + Ant Design `ConfigProvider locale`，文案 `src/locales/zh-CN.json` / `en-US.json`。
- 后端管理接口的错误 message 与买家端同一机制（运营可通过 `Accept-Language: zh-CN` 拿到中文错误，前提是有 zh_CN 资源文件）。

### 6.3 通知模板

- 模板表已按 `(template_code, channel, locale, version)` 区分，机制上已支持多语言；需要补的是“选哪个 locale”：
  - 买家账号追加 `preferred_locale`（注册时取请求 Locale，用户可改）；事件里不带文案，只带 locale 或由通知模块按 userId 查；
  - 模板查找回退链：`(code, channel, locale)` → `(code, channel, en-US)`；
  - 模板变量中的金额、日期在渲染时按 locale 格式化。
- 短信（Twilio）需注意各语言的字符集与分段计费（UCS-2 70 字符 / 段）。

## 7. 第二阶段：逐模块迁移顺序

前提：并行的“错误码枚举化”切片合并之后再做（避免同一行冲突）。每个模块一个 PR：把字面量换成 `MessageText.variant(...)` 或默认文案，把文案加进 properties，把模块路径加进 semgrep 规则的 include。

| 顺序 | 模块 | 字面量 | 理由 |
| --- | --- | ---: | --- |
| 1 | trade（含 PriceChange、details.reason、LineVerdict） | 30 | 买家结算主链路，最先可见 |
| 2 | web-buyer | 33 | 买家端接口层 |
| 3 | aftersale | 31 | 买家售后 |
| 4 | payment、promotion、user | 21 | 买家可见 |
| 5 | fulfillment（含 undeliverableReason 原因码） | 33 | 买家物流 + 运营 |
| 6 | inventory、product、search、cs | 83 | 以运营可见为主 |
| 7 | settlement、merchant、channel-*、web-open | 28 | 运营 / 开放接口 |
| 8 | web-admin | 56 | 运营后台，最后 |

同时把 `CsrfFilter`、Bean Validation 字段消息、`invalid("...")` 小工具一并迁移。

## 8. 守护收紧计划

| 阶段 | semgrep `biz-message-literal` | 守护测试 |
| --- | --- | --- |
| 第一阶段（本切片） | ERROR，include 限定已迁移路径 | 枚举 ↔ 资源逐字一致；引用的 key 存在 |
| 第二阶段每迁移一个模块 | 把模块路径加进 include | 不变 |
| 第二阶段完成 | 去掉 include 限制（全仓 ERROR）；补充拼接 / `String.formatted` 变体 | 追加“资源里没有被引用的 key”提示（防止死文案） |
| 加第二种语言时 | — | 追加“新语言文件缺多少 key”的报告（不阻断，回退英文） |

## 9. 第二阶段进度

### X 组（2026-11-03，iteration-4 #260–#269）

- 范围：product（含发品协议）、listing、search、promotion、inventory、user、merchant、platform-config、web-open。
- 迁移 179 处：`new BizException` 字面量 99 处（product 35、inventory 35、promotion 9、search 8、user 8、merchant 2、web-open 2）+ 小工具调用 79 处（`ProductSupport.require` 27、`FloorContent.invalid` 13、promotion `invalid(field, …)` 39）+ 发品协议 revision 冲突 1 处（2 种文案）。
- 新增 key 176 个（messages.properties “第二阶段 X 组” 区块）；共用错误码的变体带模块名：`COMMON_INVALID_ARGUMENT.<模块>.<变体>`（§3 补充）。
- semgrep include 已加入上述 9 个模块路径。
- 未迁移：promotion `PromoCodeOutcome.message`（跨 trade 契约，随 trade 做）、user `RiskConfigStore` 的解析异常文本、发品协议 Issue 文案（协议内容，保持英文）。

### Y 组（2026-11-03，iteration-4 #270–#279）

| 组 | 模块 | 状态 | 说明 |
| --- | --- | --- | --- |
| Y 组 | payment、fulfillment、aftersale、cs、settlement、report、notification、channel-*、web-admin、web-buyer、web-hook | 已完成（2026-11-03） | 238 处迁移、资源新增 218 条（区块“第二阶段 Y 组”；共用错误码的变体 key 为 `CODE.<模块>.<变体>`）；`undeliverableReason` 改原因码 + key（trade 展示待跟进，见 iteration-4 #273）；CsrfFilter、Bean Validation 字段消息纳入资源（#274、#275）；semgrep include 扩到以上路径（#276）；重复 key 守护（#277）。report、notification、channel-payment、web-hook 本无字面量文案。设计变更 iteration-4 #270–#279 |

### 交易（2026-11-03，iteration-4 #290–#299）

- 范围：trade（含 #239 记录的交易遗留）、营销优惠码校验结果（X 组遗留）、履约不可配送原因码的交易侧展示（Y 组 #273 跟进）。
- 迁移 107 处：`new BizException` 字面量 30 处（含 `RefundLedger` 两处 `formatted`）+ 包装工具 45 处（`CheckoutActionHandler.Invalid` 17、`FieldWhitelist` 5、加购判定 6、可执行操作原因 16、改地址次数文案 1 组 3 种）+ 提示记录 31 处（结算变化提示 7、购物车调整提示 8、TRADE_SUBMIT_BLOCKED details 2、限购说明字段删除 2、营销优惠码结果 10 与交易转述 1、不可配送警告 1）+ 营销兑换优惠码错误 1 处（`BuyerCouponService` 改带原因 key）。
- 新增 key 85 个（区块“第二阶段 · 交易”）；新 key 前缀：`price.change.*`（结算变化提示）、`cart.adjustment.*`（购物车调整提示）、`promo.code.*`（优惠码结果，非错误）；共用错误码 `COMMON_*.trade.*`。
- 机制补充：交易 api 记录 `PriceChange`、`CartAdjustment`、`PromoCodeView`、`ActionView`（reasonKey / reasonArgs）与营销 `PromoCodeOutcome` 都是“构造时填英文兜底 + key / 参数”，与第一阶段 `PriceWarning` 同一做法（Redis 里旧数据只有英文，滚动发布期间旧代码只认英文）；web-buyer 组件树、订单详情、提交阻断错误体按请求 Locale 解析。
- 顺带修复：换仓回滚后选仓预演缓存失效（`StockApi.evictPreview`，#295）。
- semgrep `biz-message-literal` 去掉逐模块 include，覆盖全仓 `**/src/main/**`，并补 `formatted` / `String.format` / 三元与交易提示记录的字面量模式（#296），零命中。

### 第二阶段完成情况总结（2026-11-03）

| 组 | 模块 | 迁移处数 | 新增 key | 设计变更 |
| --- | --- | ---: | ---: | --- |
| X 组 | product、listing、search、promotion、inventory、user、merchant、platform-config、web-open | 179 | 176 | iteration-4 #260–#269 |
| Y 组 | payment、fulfillment、aftersale、cs、settlement、report、notification、channel-*、web-admin、web-buyer、web-hook；CsrfFilter、Bean Validation 字段消息 | 238 | 218 | iteration-4 #270–#279 |
| 交易 | trade、营销优惠码结果、不可配送警告交易侧 | 107 | 85 | iteration-4 #290–#299 |

- 资源文件 `messages.properties` 共 780 个 key（错误码默认文案 + 计价警告 + 三组变体），无重复 key（`MessageResourceDuplicateKeyTest`）。
- 守护：§8 “第二阶段完成”一行已落实 semgrep 部分（全仓 ERROR，补拼接 / formatted 变体）；“资源里没有被引用的 key”的提示尚未做（key 有一部分由运行时拼出，如 `PriceWarning.key(code, variant)`、履约 `UndeliverableReason.text`，静态扫描会误报，需先把这些入口改成可扫描的常量，留作后续）。
- 后端提示 / 错误文案全部来自资源文件，加语言按 §5 只加一个 properties 文件 + 配置。

#### 剩余不迁移项及原因

| 位置 | 内容 | 原因 |
| --- | --- | --- |
| 交易 `OrderViews` / `BuiltinFlow` | 订单状态文案、副标题（Delivered、Refunded、Arrives by …）、时间线标签 | 展示用标签（视图模型字段），不是提示 / 错误文案；需与 buyer-web `next-intl` 的页面命名空间一起设计“展示文案” key（§6.1），另起切片 |
| 交易 `CartViews.reasonText`、`CheckoutViews` 券不可用原因（`CouponOptionView.unusableReason`）、`ActionPermission.reason` | 购物车失效短标签、券候选不可用说明、组件操作不可用说明 | 同上，属于组件展示字段 |
| 交易 `RiskTicketView.message` | 付款风控说明 | 无消费方（付款编排只用 decision 与 ticket），保持英文 |
| web-admin 订单可执行操作 reason | 运营后台展示 | trade 已给 reasonKey；运营后台一期只有中文使用者，按 §6.2 优先级最低，随 admin-web 多语言一起做 |
| 交易 `PriceWarnings.literal` | 转述无 key 的外部自由文案 | 只剩旧报价 / 测试替身会走到；保留兼容入口 |
| user `RiskConfigStore` | RISK_CONFIG_INVALID 的解析异常文本 | 内容来自 JSON 解析器，不能做成固定 key（X 组 #265 ②） |
| 发品协议 Issue（`ListingValidator` 等） | 给发品 Agent 的英文校验说明 | 协议内容，与技能包、JSON Schema 同口径，保持英文（X 组 #265 ③） |
| settlement 记账校验、aftersale 内部状态、channel-* 技术英文 | 内部 / 运营可见的技术文案 | 已迁为 key 但措辞未改写，是否改成面向用户的句子另议（Y 组 #278） |
| 邮件 / 短信模板、前端文案 | — | 不在后端提示文案范围，见 §6 |
