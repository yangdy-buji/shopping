# 提示文案 I18N 规划（用 code 代替写死的文案）

> 2026-11-02 起草。第一阶段（机制 + 计价警告）已实现，设计变更见 `iteration-4.md` “提示文案 I18N（#230–#239）”。
> 2026-11-09 前端多语言（切片 H）已实现：buyer-web next-intl、admin-web react-i18next，见 §6 与 `iteration-5.md` “前端多语言 H（#560–#589）”。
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

## 5. 加一种语言的步骤（以西班牙语 es-US 为例）

只加资源文件与登记，不改业务代码；缺的 key 一律回退缺省语言。

| 端 | 加的文件 | 登记的地方 | 守护 |
| --- | --- | --- | --- |
| 后端（错误 / 提示文案） | `common-core/src/main/resources/i18n/messages_es_US.properties`（UTF-8，MessageFormat，撇号 `''`） | `shop.i18n.supported-locales=en-US,es-US`（环境变量 `SHOP_I18N_SUPPORTED_LOCALES`） | app `MessageResourceGuardTest`：key 在基础文件里、占位个数一致 |
| buyer-web | `frontend/buyer-web/messages/es-US.json`（结构同 en-US.json，ICU，撇号 `''`；只放已翻译的 key） | `src/i18n/config.ts` 的 `SUPPORTED_LOCALES` 追加 `"es-US"` | `src/i18n/i18n.test.tsx`：key 都在 en-US.json、占位与标签一致；typecheck 校验代码引用的 key |
| admin-web | `frontend/admin-web/src/locales/es-US.json`（key 为中文原文，值为译文，i18next `{{name}}` 插值） | `src/i18n/index.ts` 的 `SUPPORTED_LOCALES` 与 `resources`；`src/i18n/antd.ts` 的 `ANTD_LOCALES` 加 Ant Design 语言包 | `src/i18n/i18n.test.ts`：key 都在 zh-CN.json、插值一致 |
| 通知模板 | 后台“通知模板”为每个 (模板, 渠道) 新建 locale = es-US 的版本并发布 | 买家 `preferred_locale` 尚未建（§6.3），先只能发缺省语言 | — |

注意：
- buyer-web 只有一种语言时不读请求头（保持首页、类目、详情页的 ISR）。加第二种语言后 `src/i18n/request.ts` 会读 Cookie `SHOP_LOCALE` 与 `Accept-Language`，这些页面变为按请求渲染；要保留 CDN 缓存，需按语言区分缓存键（`Vary: Accept-Language` 或改为 URL 前缀），属上线前要决定的事（iteration-5 #586）。
- 服务端渲染调后端时 `serverFetchPublic` 默认带缺省语言；多语言后调用方传 `locale: await getLocale()`。
- 政策页正文是 CMS 内容（iteration-5 #520）：加语言时在后台为每种语言发布各自的版本（是否按 locale 区分版本随第二种语言确认）；静态回退为英文原文。Prop 65 警示语在资源里。两者译文须经律师审阅后再上线。
- 测试资源 `common/src/test/resources/i18n/messages_fr.properties` 已证明后端只需加文件 + 配置（`ShopMessagesTest`）。

## 6. 前端与通知模板（2026-11-09 已实现前端；通知模板选语言未做）

### 6.1 buyer-web（next-intl 4.14.9）——已实现

| 项 | 做法 |
| --- | --- |
| 接入 | `next.config.ts` 用 `createNextIntlPlugin("./src/i18n/request.ts")`；不加 URL 前缀 |
| 语言 | `src/i18n/config.ts`（支持列表，第一个为缺省 en-US）；`negotiate.ts`：Cookie `SHOP_LOCALE` → `Accept-Language`（精确匹配 → 同语言无地区的条目 → 缺省，与后端 AcceptHeaderLocaleResolver 同规则）；只有一种语言时 `request.ts` 不读请求头 |
| 资源 | `messages/en-US.json`，1,351 条；命名空间：组件按路径（`trade.checkoutView`、`account.loginForm`）、页面 `page.*`、法律页标题与外壳 `legal.*`（政策正文是 CMS 内容，按语言在 CMS 出版本）、lib 展示函数 `lib.*`、通用 `common`（如 `common.genericError`）；ICU MessageFormat，撇号写 `''` |
| 取文案 | 客户端组件 `useTranslations(ns)`，异步服务端组件 `await getTranslations(ns)`；lib 的展示函数（状态文案、券面、限购说明等）接收调用方传入的 translator（`Translator<"lib.xxx">`），不在 lib 写死英文；后端码 → 文案用 `codeText(t, group, code, fallback)`（未登记的码回退后端英文或码本身） |
| key 校验 | `src/i18n/global.d.ts` 把 en-US.json 声明为 next-intl 的 `Messages`，引用不存在的 key 时 typecheck 失败 |
| 下发 | 根布局只下发全站客户端组件的命名空间（`src/i18n/scopes.ts` GLOBAL），各路由由 `app/{目录}/layout.tsx` 的 `ScopedMessages` 追加本路由需要的命名空间（首页在 page.tsx）；服务端组件直接读全部文案 |
| SEO | `<html lang>` 取当前语言；页面 `metadata` 改为 `generateMetadata` + `getTranslations`（标题、描述、法律页、兜底标题） |
| 格式化 | 日期 `src/lib/format.ts`（`formatDate` / `formatDateTime` / `formatBusinessDate`，保留各处原有的时区与选项，只把 "en-US" 换成当前语言）；金额 `formatMoney(m, locale)`（仍以后端 Money 为准，不在前端算）；服务时段的 12 小时制保留手写（Intl en-US 在 AM / PM 前用窄空格，会改变既有文案） |
| 请求语言 | api-client `request` 默认带 `Accept-Language` = `<html lang>`；SSR `serverFetchPublic` 带解析出的界面语言（不透传浏览器请求头，结果可缓存） |
| 守护 | ① ESLint `i18next/no-literal-string`（mode all，error，`i18n-guard.mjs` 的排除表与例外清单）；② `src/i18n/literals.test.ts` 补扫 ESLint 看不到的位置（大写常量、默认参数、原生元素事件属性），白名单写明原因；③ `i18n.test.tsx`：ICU 语法、其他语言文件 key 与占位、每个路由客户端组件用到的命名空间都已登记 |
| 测试 | `src/test/i18n-setup.ts` 把 next-intl 换成同一份 en-US.json 上的 createTranslator（组件测试断言的仍是真实英文） |

### 6.2 admin-web（react-i18next 17 + i18next 26 + Ant Design locale）——已实现

| 项 | 做法 |
| --- | --- |
| 缺省语言 | zh-CN：现有文案全部是中文，运营一期只有中文使用者；en-US 资源只有菜单与框架 96 条，未加入支持列表（补齐后登记即可） |
| 资源 | `src/locales/zh-CN.json`（2,661 条）、`en-US.json`；key 即中文原文（keySeparator / nsSeparator 关闭），代码里 `t("订单号")` 可读；插值 `{{name}}` |
| 取文案 | `src/i18n/index.ts` 同步初始化（resources 内联），导出 `t`：组件与模块级常量（状态表、列定义）都能用；切换语言写 localStorage `admin.locale` 后整页刷新 |
| Ant Design | `ConfigProvider locale={antdLocale(i18n.language)}`（`src/i18n/antd.ts`，zh_CN / en_US） |
| 范围 | 全部 110 个源文件（框架、菜单、表格列头、表单校验提示、全局错误提示与各页面），不是分批；剩余清单为空 |
| 守护 | ESLint `i18next/no-literal-string`：含中文的字面量必须经 `t(…)`（新增页面同样适用）；`src/i18n/locales.test.ts`：去掉注释与 `t(…)` 后源码里没有中文、每个 key 都登记在 zh-CN.json、zh-CN.json 没有没人用的 key |
| 后端错误 | 请求带 `Accept-Language: zh-CN`；后端还没有 `messages_zh_CN.properties`，错误 message 仍是英文（与改动前一致：浏览器原本也发中文 Accept-Language） |

### 6.3 通知模板——未做（记录）

- 模板表已按 `(template_code, channel, locale, version)` 区分；买家账号还没有 `preferred_locale` 字段，`UserRecipientResolver` 固定给 `en-US`。本切片按任务说明不加字段，待第二种语言确定时一起做：
  - 买家账号追加 `preferred_locale`（注册时取请求 Locale，用户可改）；事件里不带文案，由通知模块按 userId 查；
  - 模板查找回退链：`(code, channel, locale)` → `(code, channel, en-US)`；
  - 模板变量中的金额、日期在渲染时按 locale 格式化。
- 短信（Twilio）需注意各语言的字符集与分段计费（UCS-2 70 字符 / 段）。

### 6.4 剩余（前端）

| 项 | 原因 / 建议 |
| --- | --- |
| 后端给的展示标签：订单详情 `statusText` / `subText`、时间线 `label`、券不可用原因 `unusableReason`、可执行操作不可用原因 `ActionPermission.reason`、组件树 `PageMessage` | 后端只给英文、没有码（#299）；前端按码映射会复制后端判定（如“已签收显示 Delivered”）。建议交易视图追加 `statusCode`、`subTextKey` + `subTextArgs`、时间线 `code`，前端映射（iteration-5 #585，需确认） |
| 管理后台 en-US 只有菜单与框架 | 运营一期只有中文使用者；需要英文界面时补齐 en-US.json 再登记 |
| 政策正文（CMS）、Prop 65 译文 | CMS 版本按语言区分待确认；译文须律师审阅 |
| 多语言后的缓存键 | 见 §5 注意 |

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
