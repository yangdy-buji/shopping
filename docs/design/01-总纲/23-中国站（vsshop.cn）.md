# 中国站（vsshop.cn）

**状态**：用户 2026-12-02 批准（§7 十项“都按建议”）。系统未上线前大步改动，2026-12-02 起立即开工，先做对美国站无影响的“去美国假设”切片（§9 C0）；中国站上线以中国实体、ICP 备案与商户号进度为准。实施进度见 `docs/plans/cn-site.md`。

**来源**：Roo 文档库 shopping 空间 D2《中美双站点架构改造方案》v1.2（本地副本 `~/.cache/shop-plans/D2-v1.2.md`）、D3《移动多端》v2.0 的后端缺口 G1–G10；已定事项见 `docs/handoff.md`「D1–D3 方案的待确认事项」。本文把 D2 落到代码层，代码事实按 main `4b59b1219` 核对（文中路径省略 `src/main/java/com/yuanyuan` 前缀）。设计变更登记在 `docs/design-changes/cn-site.md`（cn-#1–#18）。

**和 D2 v1.2 的主要差别**：D2 把币种写成“把写死的 USD 缺省值改为取站点币种”。核对后发现现在的代码**根本表示不了人民币**：`Money` 构造时只接受 USD（见 §3）。去掉美国假设是中国站的第一块工作，工作量比 D2 估的大，阶段 2 的时间要相应顺延（§7 第 10 项）。

---

## 1. 目标与边界

**目标**：同一套代码再部署一套中国站，面向境内消费者做境内交易（下单、微信支付 / 支付宝、快递发货、售后、退款、对账、发票），客户端是中国站 Web（buyer-web 的 zh-CN 构建）和微信小程序（uxapp）。

**不做（本期）**：
- 跨境进口（1210 / 9610、三单对碰、实名限额）、美国站跨境直发：阶段 5 另立项目。
- 两站共享商品、账号、后台、库存：都按部署隔离（B5、B7、B12）。
- App（阶段 4，同一份 uxapp 代码）、多商家入驻。
- 中国站英文界面（B8）。

**算失败的情况**：
- 任何改动改变了美国站的行为（金额、税、时区、文案、接口字段）。
- 中国站订单悄悄用上美国站的提供方（Stripe Tax、EasyPost、SMTP 等），或中国站个人信息出境。
- 买家在微信里付了钱，订单没变成已支付；退款没回到原路。

## 2. 已确认的事项（2026-11-29，用户“都采用你的建议”）

| # | 决定 | 本文落在 |
|---|---|---|
| B1 | 经营范围：日用百货、礼品、家居、服装、化妆品零售；首期不做需许可的类目 | §5.11 |
| B2 | `vsshop.cn` + 阿里云（接入商待确认） | §5.12 |
| B3 | 微信支付 / 支付宝**直连**商户号 | §5.6 |
| B4 | 中国站业务身份 `vsshop.2c` | §5.3 |
| B5 | 两站各一套后台 | §5.12 |
| B6 | 按 Host 解析站点，每个部署只登记自己的域名 | §5.3 |
| B7 | 商品不跨站共享，各站独立建品，提供导出 / 导入工具 | §5.11 |
| B8 | 中国站只中文，按部署固定语言 | §5.10 |
| B9 | 价内含税，平台自己算；电子发票接第三方，做成可替换的插件 | §5.8 |
| B10 | 功能开关暂不按身份灰度（两套部署各一套开关） | — |
| B11 | 部署配置覆盖身份配置；美国站种子数据在中国站库里停用；迁移只做前向兼容 | §5.4 |
| B12 | 两站账号不共用；站内 Web、小程序、App 共用账号；登录用手机号验证码 + 微信授权 | §5.9 |
| B13 | 包邮门槛、定价、售后按国内竞品另算（建议 59–99 元包邮之间测算）；七天无理由退货 | §5.11 |
| B14 | 首期只卖境内货 | §1 |
| B15 | 履约模式建模跨境立项时再定 | §1 |
| C1 | 小程序用中国实体注册，同时注册开放平台拿 `unionid` | §5.9 |
| C3 | 后端加 `X-Client-Type` / `X-App-Version`（冻结后） | §5.9 |

## 3. 先说结论：代码里的美国假设（量化）

| 假设 | 现状（main `4b59b1219`） | 规模 |
| --- | --- | --- |
| 金额只能是美元 | `common-core/…/common/Money.java:23-25` 构造时 `if (!USD.equals(currency)) throw`；`Money.usd(` 206 处、`Money.zero()` 107 处、`Money.USD` 17 处；物流契约 `RateQuote.rate`、税的 `FallbackTaxCalculator` 也按美元算 | 主代码 60 个文件 84 处 `"USD"` 字面量 |
| 表缺省币种 | `DEFAULT 'USD'` | 29 个迁移、49 张表 |
| 业务日时区 | `America/Los_Angeles`（`modules/report/…/BusinessDay.java:13` 为常量，但大量直接写） | 主代码 124 个文件、18 个迁移、`application.yml:791`、两个前端 |
| 站点身份写死 | `BizIdentityRules.SITE_AND_MODE = "vsmall.2c"`（`modules/platform-config/…/BizIdentityRules.java:19`）；各渠道 `@Value("${shop.biz.site-identity:vsmall.2c}")`（支付、税、物流、消息、客服工具），该键在 `application.yml` 里**从未设置**；`"self.vsmall.2c"` 9 处（agent、growth、selection）、`"dropship.self.vsmall.2c"` 3 处 | 约 20 处 |
| 英制单位 | `package.weight_oz / length_in…`、`packaging_preset`、`shipping_rule`、`delivery_item.weight_lb`（`V202612084100`）；物流契约 `Parcel(weightOz, lengthIn…)` | 18 个主代码文件 |
| 美国地址 | spi-base `Address(line1, line2, city, state, postalCode, country)`，没有区县；`user_address.region` 为州代码、`country DEFAULT 'US'`；`delivery_order.receiver_state CHAR(2)`；`ReceiverSnapshot` 没有区县；选仓依赖 `zip3_region` / `shipping_zone` | — |
| 美元金额规则 | 卡类最低 $0.50（`CardMinimum`、`ChannelRouter:55,91`、`CheckoutPaymentService:127-130`、`PriceHint.BELOW_CARD_MINIMUM`）；`ChannelRouter.DEFAULTS` 内置 USD 回落规则 | — |
| 登录只有邮箱 | `otp_challenge.channel DEFAULT 'EMAIL'`，`/auth/otp/send` 只收邮箱；第三方登录只有 GOOGLE / APPLE | — |

**做法**：先做一组对美国站**不改行为**的切片，把这些假设变成站点参数，每片都用测试守住“美国站结果不变”，再上中国站功能（§9 的 C0 组）。这组切片改 `common-core`、`spi-*`、迁移，门禁走全量。

## 4. 总体方案

```text
            同一套代码、同一个镜像
     ┌──────────────┴──────────────┐
  美国站部署（海外）              中国站部署（阿里云，ICP 备案）
  www.vsmall.cc                    www.vsshop.cn + 微信小程序
  site-identity = vsmall.2c        site-identity = vsshop.2c（profile cn）
  USD / en-US / America/LA         CNY / zh-CN / Asia/Shanghai
  Stripe、PayPal、Stripe Tax、     微信支付、支付宝、价内含税、
  EasyPost、SES                    快递鸟、阿里云短信、电子发票
  MySQL / Redis / OpenSearch / 对象存储 / 密钥：各自一套，数据不互通
```

- 站点差异只放三处：**部署配置**（profile `cn`：站点身份、币种、时区、语言、接入包绑定）、**身份配置**（`shop.biz.identities` 上的能力绑定）、**接入包**（新的支付、物流、短信、发票包）。业务代码不写 `if (site == CN)`。
- 每个部署只服务一个站点：Host 解析（B6）只用来**拒绝**不属于本部署的域名，不做多站分流。以后一个部署要服务多个站点时，再把站点参数改成按请求取。

**备选与取舍**：

| 方案 | 取舍 |
| --- | --- |
| 两套代码（fork 一份中国站） | 每次改动做两遍，很快漂移。不取 |
| 一个部署服务两个站点（按请求切站点） | 数据要出境、站点参数要全部改成按请求取，复杂度高。不取（B5、B6） |
| **同一代码、两套部署，站点参数按部署固定**（本文） | 改动集中在“去美国假设”，之后中国站主要是加接入包和配置 |

## 5. 分领域设计

每节按“现状 → 改造 → 验收”写。

### 5.1 金额与币种

**现状**：见 §3。`offer_price`、父单、子单、包裹等表都有 `currency` 列，买家接口的 Money 是 `{amount, currency}`，前端 `formatMoney` 按返回的币种格式化。

**改造**（cn-#1）：
1. `Money` 接受任何 ISO 4217 币种，按币种精度舍入（CNY、USD 都是 2 位；零小数位或 3 位小数的币种先拒绝，用到时再放开）。加减、比较两边币种不同时抛异常（现在只有一种币种，没有这个检查）。
2. 新增站点参数 `shop.site.currency`（缺省 USD），由 `SiteContext`（common-core，只读、启动时定）提供。`Money.usd(…)`、`Money.zero()` 按模块逐步改成 `Money.of(…, site.currency())` / `Money.zero(currency)`；改完一个模块就用 semgrep 规则禁止该模块再出现 `Money.usd(` 和不带币种的 `Money.zero()`（`.semgrep/` 新规则，按目录逐步收紧）。
3. 代码写库时一律显式写币种；表上的 `DEFAULT 'USD'` 不改（共享迁移只做前向兼容，改缺省值对美国站没有收益），由一条集成测试保证中国站下单链路写出的行都是 CNY。
4. 物流契约 `RateQuote.rate`、税的回落计算按请求币种算（随 §5.6–5.8 的契约小版本一起）。

**实现（C0-2、C0-3，cn-#21、#22）**：`SiteContext` 与 `SiteIdentity` 一样是进程级只写一次的值（`shop.site.currency`，`application.yml` 显式写 USD）；`Money.supported` 只认两位小数的币种。C0-2 迁移 common-core、common、trade、payment，C0-3 迁移其余平台模块并让 semgrep 规则 `money-explicit-currency` 覆盖平台全部主代码；备用税与州规定费用按请求币种算。spi 契约的空值缺省随 §5.6–5.8 的契约小版本改，美国服务商的接入包、b2b（只收 USD）不改（cn-#22）。卡类最低额（`CardMinimum`）与 `ChannelRouter` 内置的 USD 路由随支付契约 1.1（C3-1）改。

**验收**：美国站全部单测、集成测试、E2E 结果不变；中国站 profile 下的下单 → 支付 → 退款 → 结算凭证全链路金额都是 CNY；混币种运算抛异常有测试。

### 5.2 业务日与时区

**现状**：业务日按 America/Los_Angeles，124 个文件直接写时区，`BusinessDay` 是现成的常量类。

**改造**（cn-#2）：`shop.site.business-zone`（缺省 America/Los_Angeles，中国站 Asia/Shanghai）；`BusinessDay` 改为读站点参数，各处 `ZoneId.of("America/Los_Angeles")` 改成用它；semgrep 规则禁止新写。迁移里写死的时区（18 个，多为报表与定时任务的种子）在中国站库里由 profile `cn` 的启动校验检查：发现仍是美西时区的配置项就拒绝启动并列出键名。前端（buyer-web、admin-web）的业务日时区从站点设置接口取。

**实现（C0-4，cn-#23）**：`SiteContext.businessZone()` 与站点币种同一机制（`shop.site.business-zone`，`application.yml` 显式写 America/Los_Angeles）；主代码 99 个文件已迁移，定时任务的 cron 时区写 `"${shop.site.business-zone}"`，仓库 / 门店时区为空时回落站点时区；semgrep 规则 `business-zone-explicit` 禁止主代码再写 `"America/Los_Angeles"`。迁移里写死时区的启动检查随 profile `cn`（C1-1），前端取时区与 OpenAPI 说明文字随站点设置接口（C1-2）。

**验收**：美国站日报、对账、截单、冷静期、超时任务的边界测试不变；中国站 profile 下按北京时间切日有测试。

### 5.3 站点识别与业务身份

**现状**：`BizIdentityApi.resolve(sellerId, fulfillmentType, shipNodeType)`（`BizIdentityApi.java:25`）用常量 `SITE_AND_MODE` 拼站点段；`forExtensions` 在商家未知时回落 `vsmall.2c`（`BizIdentityApi.java:39`），被 11 个主代码文件调用；网关按 Host 分虚拟主机（`deploy/docker/nginx/templates/domains.conf.template`），转发 `X-Forwarded-Host`；后端 `server.forward-headers-strategy: none`，只信 `shop.security.trusted-proxies` 里的代理。

**改造**（cn-#3、cn-#4）：
1. **站点身份唯一来源**：`shop.biz.site-identity`（美国站显式写 `vsmall.2c`，中国站 `vsshop.2c`）。`SITE_AND_MODE` 改为读它；`forExtensions` 的回落、渠道里的 `@Value` 缺省、9 处 `self.vsmall.2c` 与 3 处 `dropship.self.vsmall.2c` 字面量都改成由站点身份拼出（`self.` + site、`dropship.self.` + site）。站点身份是进程级只写一次的值（`common.site.SiteIdentity`，启动早期由配置写入；cn-#19）。
2. **Host 校验**：`shop.site.hosts`（列表）登记本部署服务的买家域名。web-buyer 入口过滤器在可信代理链之后读 Host，不在列表里返回 `421 Misdirected Request`（错误码 `COMMON_SITE_HOST_UNKNOWN`），不回落到缺省站点。**列表为空时不校验**，美国站不设（保持现状）；只有 profile `cn` 设置。列表除公开域名（`www.vsshop.cn`、小程序用的 API 域名）外，必须包含内部来源：buyer-web 服务端渲染经 `API_INTERNAL_URL`（compose 里是 `web:8080`，缺省 `localhost:8080`）直连后端、健康检查、运维脚本与端口转发用的主机名。 **额外主机名**（cn-#83）：运行参数 `site.extra-hosts`（`sys_config`，逗号分隔，格式同 `shop.site.hosts`）在基础名单之外再放行，后台“参数与功能开关”里改了即时生效、记审计，新增对外域名不用改环境文件重新部署；基础名单为空（美国站）时仍不校验，读参数出错时只按基础名单判断。容器内部来源（`web:8080` 等）仍写在 `shop.site.hosts`。
3. **整体校验（先做，也保护美国站）**：启动时（Flyway 之后、Web 接请求之前，web 与 worker 都执行；一次性命令角色 `migrate`、`staff-import`、`site-init` 不执行）检查：`shop.biz.site-identity` 已配置；站点身份已登记且启用；**本站点子树**里每个启用的、可下单的身份（`self.*`、`dropship.*`、`voucher.*`、`credential.*`）在支付、物流、税三项能力上提供方列表非空，且每个提供方的连接能解析（身份上的连接，否则该提供方的默认连接或隐式沙箱连接）。失败就拒绝启动并列出全部身份与能力。只校验配置，不检查包已加载、就绪（接入包不是启动必需，就绪由健康检查反映）；不校验 `2b` 与其他站点的子树：中国站库里由共享迁移种下的美国站身份在初始化脚本停用之前是启用的，校验它们会让中国站首次启动失败（cn-#19）。

**验收**：中国站下单的 `trade_order.biz_code` 以 `.vsshop.2c` 结尾；未登记的 Host 返回 421；故意删掉中国站的税绑定，应用拒绝启动。

**实现（C1-1，cn-#25）**：Host 校验为 common `SiteHostFilter`，只挂买家接口，列表项带端口时须端口相同；`ErrorCategory` 新增 421。`biz_code` 的验收要等中国站支付、物流、税接入包（C3）。

### 5.4 配置与种子数据

**现状**：身份配置写在镜像内的 `application.yml`（根 `2c` 在第 274 行绑定 `stripe-tax`、`smtp`、`easypost`、ai 等；`vsmall.2c` 在 351 行绑定 `[stripe, paypal]`），一期配置源只有配置文件；两站跑同一组迁移，美国站的身份（`V202612229001`、`V202612229431`）、支付路由 USD 规则（`V202612223501`、`V202612228602`）、`zip3_region`、`site.legal.*` 默认值也会进中国站库。

**改造**（cn-#5）：
1. **把根 `2c` 上的能力绑定下移到 `vsmall.2c`**（cn-#5）。profile 只能叠加、删不掉基础 `application.yml` 里的键，所以“在 `cn` profile 里覆盖根绑定”挡不住遗漏：根 `2c`（`application.yml:274` 起）现在绑了 tax（stripe-tax）、messaging（smtp，生产是 SES）、logistics（easypost）、ai（Claude / Octopus 的美国节点）、analytics（posthog）、trend（youtube）、publish（ayrshare、zernio）。中国站身份挂在 `2c` 下，漏一项就会把中国站数据发到这些境外服务（与 §5.13 冲突）。做法：这些 `capabilities` 全部移到 `vsmall.2c`，根 `2c` 只留场景包（`scenes`）与平台默认包（`PlatformDefaultPackage.ROOT = "2c"`，平台扩展实现两站共用）。对美国站是等价移动：美国站的身份都在 `vsmall.2c` 之下，代码里直接按 `2c` 取的只有平台默认包与场景包（`SceneSettings.java:150`）；实现时再 grep 一遍按 `2c` 解析能力的调用，并用“移动前后每个美国站身份的合并配置完全相同”的测试守住。之后中国站不继承任何美国站绑定，每项能力都要在 `vsshop.2c` 上显式绑定。
2. **profile `cn`**（`application-cn.yml`，随镜像发布，中国站部署设 `SPRING_PROFILES_ACTIVE=…,cn`）：站点参数（§5.1–5.3）、`shop.i18n.supported-locales: zh-CN`；`vsshop.2c` 绑定 payment `[wechatpay, alipay]`、tax `cn-inclusive`、logistics `kdniao`、messaging `aliyun-sms`（邮件只有员工收的内部通知，经 `smtp` 走 Amazon SES，cn-#106）；**ai、analytics、trend、publish 在中国站不绑定**（见 §7）；站点设置里 GA4、PostHog 关闭。连接只写中国站的凭证引用。美国站的连接仍在基础配置里，但中国站身份不引用它们。
3. **种子数据**：中国站身份 `vsshop.2c`、`self.vsshop.2c`（及 `dropship.`、`voucher.`、`credential.`）、CNY 支付路由用**普通迁移**种下但缺省停用（美国站库里也有这些行，停用、不生效）。共享迁移在中国站库里种下的美国站身份（`2c` 子树里的 `vsmall.*`）、B2B 身份 `2b` 子树与 B2B 开关、USD 路由，由中国站的站点初始化命令角色 `site-init`（与 `migrate`、`staff-import` 同类的一次性任务：迁移之后、web / worker 启动之前运行，幂等，`scripts/cn/init-site.sh` 调它）停用，并启用中国站的行、写 `site.legal.*`、备案号等。不按部署区分迁移目录（避免两站库结构分叉）。启动校验只看本站点子树、且命令角色不执行（§5.3，cn-#19），所以 `site-init` 能在中国站身份停用时启动；web / worker 启动时中国站身份已启用，库里残留的美国站身份也不影响。
4. 法律主体、客服电话与服务时间（G9）、ICP 备案号、公安备案号放 `sys_config`（`site.legal.*` 沿用，新增 `site.icp-no`、`site.psb-no`、`site.service.phone`、`site.service.hours`），经站点设置接口给前端。

**验收**：中国站库初始化后，后台「扩展与接入」里美国站身份全部停用、中国站身份的合并配置不出现任何美国站连接；美国站库里中国站的行全部停用。

**实现（C1-1，cn-#25）**：`application-cn.yml` 与 `site-init` 命令角色已实现（`scripts/cn/init-site.sh`）；`site-init` 还关闭 B2B 与聊天开关、写 `shop.site-init.sys-config` 指定的已登记参数。中国站身份种子迁移 V202612229610；CNY 支付路由随 C3-1，`site.icp-no` 等键随 C1-2。启动时美西时区残留：配置项拒绝启动，仓库与门店数据只记 ERROR（只能在后台改，拦启动会卡死首次启动）。

### 5.5 地址与单位

**现状**：见 §3。地址校验与选仓的“就近”规则（`NEAREST_ZONE`）依赖美国邮编体系。

**改造**（cn-#6）：
1. **契约**：spi-base `Address` 加 `district`（区 / 县）和 `regionCode`（行政区划代码，6 位），小版本 1.x，新字段可空、美国站不填。
2. **表**（只加列）：`user_address` 加 `district`、`region_code`；`delivery_order` 加 `receiver_province`、`receiver_city`、`receiver_district`、`receiver_region_code`（不放宽 `receiver_state CHAR(2)`，美国站继续用它）；`ReceiverSnapshot`、`BuyerApi.AddressSnapshot`、`FulfillmentApi.PostalAddressDto` 加对应字段。
3. **行政区划数据**：表 `geo_region`（code、name、level、parent_code），用民政部行政区划代码初始化（迁移种入，美国站不使用）；买家地址表单省 / 市 / 区三级联动，接口 `GET /api/buyer/v1/geo/regions?parent=`。手机号按中国大陆 11 位校验（站点参数决定校验规则）。

   **数据（cn-#107）**：迁移 `V202612229920` 种入民政部《2023 年县以上行政区划代码》3206 条（31 省级、365 地级、2810 县级，不含港澳台）。直辖市的区县直接挂省级；省直辖县级单位（仙桃、济源、五指山、石河子等）作为省下的地级叶子，地址显示“湖北省 仙桃市”；不设区的地级市（东莞、中山、儋州、嘉峪关）本身是叶子。每年调整用同样规则追加迁移（撤销的置 `enabled = 0`）。
4. **选仓**：新增按省份距离的就近规则 `NEAREST_PROVINCE`（省份到仓的时效表，表配置）；`zip3_region` / `shipping_zone` 在中国站不用。
5. **单位**：库里保持英制列不动，中国站在**边界换算**（后台录入与展示用克 / 厘米、快递鸟接入包里转换），换算放在 common-core 的单位工具类里，一处实现。（备选：统一改公制存储，改动面大且碰美国站数据，见 §7 第 1 项。）

**验收**：中国站地址的保存、结算、打单、面单打印、轨迹里省市区完整；美国站地址接口与快照字段不变（新字段为空）。

**实现（C0-5，cn-#24）**：站点参数 `shop.site.country`（US / CN）决定地址校验分支，每个站点只收本国地址；`delivery_order` 复用已有的 `receiver_city`，只加 `receiver_province`、`receiver_district`、`receiver_region_code`，中国地址 `receiver_state` 写空串；`geo_region` 归 user 模块，中国地址以 `regionCode` 查表（必须是启用的末级），省市区名称以表为准；联动接口公开、缓存 1 小时；物流与税契约版本号不升（新字段可空）。单位工具 `com.yuanyuan.common.unit.Units`。行政区划数据待下载种入；`NEAREST_PROVINCE` 随 C3-3。

**实现（C4-2a，cn-#43）**：买家站地址表单按站点国家（根布局下发的站点参数）切换：中国站为收货人、11 位手机号、省 / 市 / 区三级下拉（选到末级得到区划码，没有区一级的市选到市即可）、详细地址、邮编选填；保存前的校验在中国地址上只按行政区划校验并补齐名称，通过即保存。地址统一显示为“省 市 区 详细地址”（直辖市只写一次）。后端中国地址字段错误按请求语言返回（中国站为中文）。行政区划全量数据仍待下载种入。

**实现（C4-2b，cn-#44）**：请求头 `X-Client-Type` 新增 `h5`（手机浏览器，不是原生客户端，照常走 Cookie 会话与 CSRF）。买家站提交订单与重新支付按 UA 带 `h5` / `web`；支付宝据此走手机网站支付（wap.pay，带 quit_url），微信支付仍走扫码。微信内置浏览器里提示用浏览器打开支付宝；手机上的微信扫码面板提示截屏从相册识别或改用支付宝。微信 H5 支付需商户号单独开通，开通后再评估。

**实现（C4-2c，cn-#45）**：订单详情加发票卡片（申请开票、改抬头、蓝票 PDF / OFD 下载；单位抬头必填纳税人识别号，专票另填开户信息），账户页加“我的发票”。新页面 `/promotions/{id}` 展示活动规则、满减阶梯、包邮门槛、买赠与适用商品入口，商品页活动标签可点进。结算行带商品退货政策的 `returnable`，结算页对不支持无理由退货的商品标“不支持七天无理由退货”；商品页退货文案中文化。确认收货先问一次再提交，并提示自动确认时间。中国站预付退货单显示“快递上门取件”（不打印面单）。门店自提一期没有对应能力，不做。

**实现（C4-2d1，cn-#46）**：税务设置新增页签“价内税税率（中国站）”，按税收分类编码填税率，保存为运行参数 `tax.cn-inclusive.rates`。新菜单“交易 → 电子发票”：按状态看开票记录（缺省开具失败），失败重试、人工红冲后回填全电发票号码。新菜单“资金 → 发货信息上传”：小程序订单发货信息上传失败列表与重试。两站菜单都显示，美国站为空列表或“未开”提示。

**实现（C4-2d2，cn-#47）**：员工会话带站点国家，后台页据此切换录入方式；新增后台行政区划接口。运费模板在中国站按省份选区域、金额用人民币，按重量时首重续重按公斤录入（库里仍是盎司）。仓库页新增“省份时效”（仓到各省天数，供选仓 NEAREST_PROVINCE）与“发货地址”（两站都有，写发货地址表，同时是退货收件与电子面单寄件人）。中国仓库地址加区县与区划代码，省市区名称按区划表回填，邮编选填。上线前须为每个发货仓登记发货地址（回落仓库地址时没有寄件人手机号）。供应商虚拟仓地址仍按美国地址。

**实现（C4-2e，cn-#48）**：买家站中文文案按英文键全部补齐，并有校验测试（键、占位符、ICU 渲染）。中国站文案里美国专属说法改为站点说法（¥ 等；商品详情页不显示发货地、不写“国内仓发货”，用户 2026-12-24，cn-#109；主图框正方形、要点卡片放在图集下面与购买卡片底部对齐，cn-#110），延迟发货截止时间按站点业务日时区显示，联系页客服时段读站点设置。后端买家侧提示（价格、购物车、优惠码、地址、校验缺省文案）加中文，中国站买家接口按中文返回。母语审校清单（品牌名、拼接句语序、用语、折扣写法、美国法规文案）写在 handoff，待用户。

### 5.6 支付

**现状**：契约 `shop-spi-payment` 1.0；`MethodType` 为 CARD / APPLE_PAY / GOOGLE_PAY / PAYPAL / US_BANK_ACCOUNT，`FrontAction.Type` 为 CLIENT_SECRET / REDIRECT_URL / NONE；`provider_route`（条件含币种，无身份列）与 `ChannelRouter`（内置 USD 回落）选渠道；身份决定允许哪些提供方。

**改造**（cn-#7、cn-#8）：
1. **契约 1.1**（小版本：只加枚举值与有默认值的字段）：`MethodType` 加 `WECHAT_PAY`、`ALIPAY`；`FrontAction.Type` 加 `WECHAT_JSAPI`（小程序 / 公众号 `wx.requestPayment` 参数包：timeStamp、nonceStr、package、signType、paySign）、`QR_CODE`（Native 扫码，PC 网页用）、`APP_PARAMS`（App 支付，阶段 4）；收款请求加 `payerOpenId`（可空）、`clientType`。现有 Stripe、PayPal 包检查 `switch` 是否穷举，补 default 分支。
2. **接入包** `shop-plugin-payment-wechatpay`（微信支付 APIv3：JSAPI / 小程序、Native、H5；回调验签与解密；退款；下载账单对账）、`shop-plugin-payment-alipay`（手机网站支付、电脑网站支付；异步通知验签；退款；对账单）。商户证书与 APIv3 密钥走 `secret:` 引用。
3. **路由**：`provider_route` 种入 CNY 规则（停用状态，见 §5.4）；`ChannelRouter.DEFAULTS` 的 USD 回落改成按币种查，没有规则的币种不回落（直接报错）。
4. **金额规则按币种配置**：卡类最低额改为 `payment.min-amount.<币种>.<方式>`（USD CARD 0.50 照旧）；零元单逻辑不变。
5. **前端**：小程序端调 `wx.requestPayment`；H5 在微信内走 JSAPI（需 openid，见 §5.9），微信外走 H5 支付 / 支付宝手机网站支付；PC 走 Native 二维码 / 支付宝电脑网站。成功页仍以回调为准。
6. **小程序发货信息上传**：按微信对小程序实物交易的规则，用微信支付收款的订单发货后要把发货信息（快递公司、运单号）上传到小程序发货信息管理接口，否则资金结算会受影响（具体规则接入时以微信当前文档为准）。做法：履约的“已发货”事件触发上传，快递公司编码做一张快递鸟编码 → 微信快递编码的映射表；上传失败重试并在后台列出。归入 C3-3 切片。

**验收**：模拟服务上完成 授权 → 支付 → 回调 → 部分退款 → 全额退款 → 次日对账 全链路（支付宝有官方沙箱；微信支付没有通用沙箱，用模拟服务）；用真实商户号做小额支付验证按 §7 第 8 项（每次验证前在对话里确认）；美国站支付契约测试（TCK）全过。

**实现（C3-1a，cn-#29）**：契约 1.1 已加（三层枚举同序、`CreatePaymentRequest` / `ChannelCreatePaymentCommand` 末尾加 `payerOpenId`、`clientType` 并保留旧构造器；全仓没有对这些枚举的穷举 switch）。内置美元回落只在美元站点生效；CNY 路由（微信支付、支付宝，最低 0.01 元）以停用状态种入，中国站 `site-init` 经 payment `PaymentRouteSiteApi` 启用本站币种的行、停用其余。卡类最低额改为按金额币种查 `CardMinimum`（美元 0.50，人民币无卡类下限），其他方式的最低额写在路由规则 `minAmount`；站点设置加 `minAmountHints`。`pay_transaction` 记前端动作类型、密文列加宽；支付页 CSP 按 `PAYMENT_PROVIDERS` 决定是否放行 Stripe。微信支付接入包与结账前端动作随 C3-1b。

**实现（C3-1b，cn-#30）**：接入包 `payment-wechatpay`（非关键）实现 APIv3 直连商户的 JSAPI（带 openid）/ Native 建单、查单、先查后关、退款（先查原订单总额）、回调验签解密与交易账单对账；渠道支付号 = out_trade_no = txnNo，渠道退款号 = out_refund_no。应答与回调都按微信支付公钥验签（配了公钥 ID 就核对序列号），回调时间差 ≤ 300 秒。退款的业务规则拒绝没有单独的「已全额退款」码，一律转人工核对。对账：UTC 日取北京日当天与次日两份账单按交易时间过滤，任务对微信支付取前两日，开关 `payment.reconcile.wechatpay` 缺省关。profile `cn` 登记提供方与连接 `wechatpay-main`。收银台、交易、前端调起、漏回调兜底与模拟服务随 C3-1c。

**实现（C3-1c，cn-#31）**：付款人 openid 由买家接口层按登录用户与发起端（X-Client-Type）经用户模块查得，随支付命令交给支付，买家不能自报；小程序走 JSAPI、网页走扫码。交易对微信支付先按账号做付款风控再发起（下发即可付款），没有服务端确认，提交结果返回 REQUIRES_ACTION 与下一步动作 `nextAction {type, value}`。同额、同一种动作、建单 110 分钟内的尝试复用。漏回调两道兜底：兜底查询（上次查询超过 10 分钟）覆盖已下发前端动作仍为 CREATED 的微信尝试；结果页 `payment-result?sync=true` 主动查单（同一尝试 3 秒一次）。买家端网页画二维码并轮询。H5 支付（手机浏览器）随 C4-2 支付页评估，模拟服务 wechatpay-mock 随 C5-1。

**实现（cn-#87）**：手机浏览器（微信以外）的微信支付走 H5 支付：支付契约 1.3 的建单请求带付款人 IP，前端动作为 REDIRECT_URL（微信付款页，5 分钟有效，不复用），付完回结果页查单。商户号开通后设 `WECHATPAY_H5_ENABLED=true` 才列出，缺省关。微信支付与支付宝的通知地址缺省用 `hooks.vsshop.cn`。

**实现（C3-2，cn-#32）**：接入包 `payment-alipay`（非关键）走开放平台经典网关、公钥模式 RSA2。网页下单后服务端本地签好电脑网站支付的跳转地址（前端动作 REDIRECT_URL），买家整页跳到支付宝收银台，付款后带回结果页；支付宝在买家打开地址时才建单，所以之前查单按等待付款处理；地址 30 分钟过期，每次点支付另签新地址并取消旧尝试。小程序与 App 不出支付宝。异步通知（表单）验签后回 `success`：支付契约 1.1 追加 `ParsedWebhook.ackBody`，web-hook 原样回 text/plain。退款以应答 fund_change 与退款查询为准；对账取交易账单 zip（GBK），跨北京日两份，开关 `payment.reconcile.alipay` 缺省关。漏回调兜底与结果页主动查单同微信支付。手机网站支付（wap.pay）的入口随 C4-2 支付页。

**实现（C3-3d，cn-#36）**：交易在父单全部实物子单发货后，把带运单号的正向包裹交给支付登记上传；支付只对小程序内付款（JSAPI）成功的尝试登记（网页扫码不上传），事务提交后经支付契约 1.2 的发货信息端口上传，失败按退避重试、用完记失败，后台 `GET /api/admin/v1/payment/shipping-uploads` 列出并可重试。快递编码映射放在微信支付连接参数 `express-codes`（不另建表），承运商字典里的中国九家已用正式小程序的 get_delivery_list 核对并内置，新增快递公司核对后再配（cn-#120）；映射不到的不发送。接口凭据用 stable_token 普通模式，与小程序登录共用 AppID 互不影响。纯虚拟父单在全部发券 / 发放后按虚拟发货（logistics_type 3）上传（cn-#67）；已付款子单关单后按剩余子单补登记（cn-#120）；自提与补发重传随后续切片。

### 5.7 物流

**现状**：契约 `shop-spi-logistics` 1.0（`ShippingProvider`：carriers、rates、labels、tracking、handover、addresses、webhooks），`Parcel` 为英制，`RateQuote.rate` 为 Money；接入包 EasyPost（模拟服务验证）；运费模板、包邮规则、分区运费是表配置。

**改造**（cn-#9）：
1. 契约 1.1：随 `Address` 增字段；`RateQuote` 支持任意币种（随 §5.1）。
2. 接入包 `shop-plugin-logistics-kdniao`：电子面单（顺丰为主、中通 / 圆通为备）、轨迹订阅与推送回调（验签）、快递公司字典。本地开发用模拟服务（`deploy/mocks/kdniao-mock`，与 easypost-mock 同一做法）。
3. 运费：运费模板加“按省份”的区域类型；偏远地区（新疆、西藏等）单独规则；包邮门槛按 B13 测算后配置。
4. 买家自寄退货的快递公司字典（G7）：接口 `GET /api/buyer/v1/carriers`，数据来自承运商字典里适用本站的行（中国站各行与快递鸟接入包 `carriers()` 一致，cn-#35）。

**验收**：模拟服务上完成 打单 → 面单 → 轨迹回调 → 签收 → 退货件；面单上省市区与手机号正确。

**实现（C3-3a，cn-#33）**：接入包 `logistics-kdniao`（非关键），一条连接对应一家快递公司的电子面单账号（缺省顺丰），备用快递公司另配连接。订单编号取平台幂等键，重复下单返回第一次的结果，购买因此幂等；快递鸟不询价，邮资按月结账单。顺丰面单经快递鸟取 PDF、合并打印照旧；其他快递公司只有 HTML 打印模板，打印组件另做。轨迹随下单自动订阅、推送验签；物流契约 1.1 追加 `WebhookPort.parseAll`（一次推送多单、按供应商格式应答），web-hook 原样回快递鸟要的 JSON。渠道按部署启用提供方（`shop.channel.logistics.providers`，中国站 kdniao）。履约改用站点提供方随 C3-3b，按省运费、`NEAREST_PROVINCE` 与快递公司字典随 C3-3c，小程序发货信息上传随 C3-3d，模拟服务 kdniao-mock 随 C5-1。

**实现（C3-3b，cn-#34）**：履约用站点的物流提供方（渠道 `siteProvider()`，中国站 kdniao），已有包裹按自己记录的提供方。快递鸟不能询价，打单只用发货规则做重量、尺寸、危险品限制后直接下单，邮资按月结账单。发货地址 `ship_from_address` 支持中国地址（国家、区县、区划代码），中国站须登记含区县与手机号的发货地址。美国以外的地址不套 USPS 地址校验，能否投递以快递公司下单结果为准。退货件通知快递员上门取件（买家不打印面单，只看运单号）；合并打印只收 PDF 面单。

**不配送新疆、西藏（用户 2026-12-26，cn-#125）**：在每个启用中的运费模板里用 PROVINCE 规则（65、54）勾“不配送”实现；商品页、购物车、结算页提示无法配送，结算页不显示 0 元运费和预计送达，提交与改地址由后端拦截。

**运费与配送方式（用户 2026-12-27，cn-#136）**：江浙沪皖 8 元、其他地区 12 元，固定金额不加续重，满 99 元包邮，都在后台配置；中国站只有标准配送，没有加急。

**发货期限（用户 2026-12-31，cn-#166）**：中国站付款后 48 小时内发货，周末与节假日也算（微信小程序实物电商规范的缺省时效）。预计发货日按自然日算，且不晚于下单后 48 小时所在的那天；发货单的发货期限取“预计发货日当天结束”与“付款后 48 小时”里较早的。小时数是运行参数 `fulfillment.cn.ship-within-hours`，没配按 48。门店自提与送装不套用。到期前 24 小时和超期时各给运营邮箱发一封邮件（事件 `ShipDeadlineAlert`、模板 `SHIP_DEADLINE_ALERT`），不再自动顺延；在发货中心登记了新的预计发货日，才通知买家并顺延，买家可以同意等待或取消退款。美国站的 FTC 延迟通知不变。

**实现（C3-3c，cn-#35）**：运费模板加区域类型 PROVINCE（省级区划代码前两位），按收货地址区划代码前两位匹配、先于州与全国规则，偏远省份加价或不配送都用它。选仓规则 NEAREST_PROVINCE 按“仓到省份时效表” `warehouse_province_transit` 取时效最小的仓，中国站默认链以它代替运费分区，自营规则链由 site-init 加入；美国站没有区划代码，规则不起作用。承运商字典按站点国家区分（中国九家快递），商家发货与买家自寄退货只列本站的；买家接口 `GET /api/buyer/v1/carriers` 公开、缓存 1 小时。时效表与按省模板的后台页、中国仓地址与公斤录入随 C4-2。 按重量分档在中国站用整克计算，整公斤包裹不因英制换算多进一档（cn-#74）。省份时效表只供选仓，买家页面不显示送达日期。

**实现（C3-3e，cn-#49）**：快递鸟上线修正。轨迹订阅与即时查询改用增值版 8008 / 8001（免费测试接口 1008 / 1002 付费会员开通 30 天后关闭，只在连接参数 `tracking-tier = free` 时用于沙箱与开通首月）。物流契约升 1.2，轨迹端口加带 `TrackingHint`（手机号后四位）的缺省方法；中国站履约从订单收货人手机号取后四位（买家自寄退货时买家即寄件人，没有时用发货地址手机号），商家发货订阅、买家自寄退货订阅与兜底轮询都带上，快递鸟只对顺丰传 `CustomerName`。只传后四位，日志不记。面单备注截到 20 字。保价一期不做。

**实现（上线改动，cn-#93）**：顺丰下单传 `LogisticsRouteCode=OPEN` 取 PDF 面单；面单文件只在下单后 24 小时内取得到，打单成功后立即取回、加密存库（`package_label_file`，保留 30 天），合并打印读已存的，没取到的由任务补取。退货上门取件带取件时段（北京时间 16 点前约当天，之后约次日 9–18 点），快递产品可与正向件不同。查轨迹的手机号后四位顺丰与中通都传。打单被拒时把快递鸟的说明去掉个人信息后给后台看。拣货单用中文字体。快递鸟用户 ID 与 ApiKey 只从部署配置读取。

**当前物流提供方与预计送达（用户 2026-12-26，cn-#126）**：同一站点同一时间只有一个当前物流提供方（渠道 `siteProvider()`），打单、取消、轨迹、推送、预计送达、实际运费都走它，不混用；切换只影响之后新打的单，已有包裹按自己记录的提供方。物流契约 1.4 把预计送达、实际运费列为可选端口：当前提供方有这项能力（顺丰 `logistics-sf`）时，平台自营仓发货且收货地到市的试算与结算用它给的日期，没有或失败时按“仓到省份天数”。页面只在日期来自顺丰时显示“顺丰速运”和“预计 X 月 X 日送达”。买家运费仍按运费模板。顺丰的路由推送没有签名，推送地址末段放不可猜的密钥，收到后向顺丰回查再更新轨迹。揽收后按运单号查承运商已出账的实际运费（能查的提供方），记到包裹并按差额调整运费成本；只影响成本账，不改买家付的运费，开关缺省关。面单上的托寄物印商品标题（最多 20 字，多种商品加“等 N 种”，物流契约 1.5，cn-#162），不印数量、价格和规格。

### 5.8 税与发票

**现状**：税契约 `TaxEngineProvider`（calculations、可选 transactions），平台门面 `TaxProvider`；内置回落 `FallbackTaxEngineProvider` 在收货州没有税率时抛 `CHANNEL_TAX_UNAVAILABLE`。没有发票表或模块（`order_receipt` 只在注释里预留）。

**改造**：
1. **价内含税**（cn-#10）：新增平台默认实现 `cn-inclusive`（税引擎提供方，code `cn-inclusive`）：结算时不额外加税（应付税额 0），按商品税收分类编码与税率（类目上配置，**不设缺省值**，税率取决于中国实体是一般纳税人还是小规模纳税人，见 §7）**拆出价内税额**，写在订单行上，供发票与报表用。不选“不绑税提供方”：现有回落计算在中国地址上会抛异常。
2. **发票**（cn-#11）：
   - 新契约 `shop-spi-invoice` 1.0（开蓝票、红冲、查询、回调），首个接入包 `shop-plugin-invoice-nuonuo`（诺诺；百望为备选），本地用模拟服务。外部开票服务经 **channel-tax** 接入（发票属税务，不新增渠道模块），channel-tax 对外加 `InvoiceChannelApi`。
   - 新业务模块 `invoice`（表 `invoice_request`、`invoice_record`，归属 invoice 模块；新增模块属于架构约束变更，用户 2026-12-02 批准，见 §7 第 7 项）：买家在结算或订单详情填抬头（个人 / 单位，单位须税号），**确认收货后**（或发货后 N 天自动）申请开票；售后退款后红冲重开。买家接口 `/api/buyer/v1/invoices`，后台可查、重试。
   - 事件：订阅交易的确认收货、售后退款完成；发布 `InvoiceIssued`、`InvoiceReversed`（shop-events `com.yuanyuan.events.invoice`）。
   - 模块调用矩阵新增 invoice → trade（读订单快照）、invoice → channel-tax（开票）。

**验收**：模拟服务上 下单 → 确认收货 → 开票 → 退款 → 红冲 全链路；结算页应付金额不含额外税。

**实现（C3-4a，cn-#37）**：站点参数 `shop.site.tax-inclusive`（profile `cn` 打开）让税务计价只走平台默认实现 `cn-inclusive`（进程内，不调外部引擎、不估算、不算州规定费用）：应付税 0，按运行参数 `tax.cn-inclusive.rates`（`税收分类编码=税率`，运费键 `SHIPPING`，不设缺省值）逐行拆出价内税额（净额 × 税率 ÷ (1 + 税率)，四舍五入到分），写入订单行 `included_tax_amount`、`tax_rate` 与子单 `included_freight_tax`、`freight_tax_rate`。税码在类目 / 产品上（产品覆盖类目），税率按税码集中在一张表（随纳税人类型整体变化）；税码没配税率的商品不能上架（上架原因 `TAX_RATE_MISSING`）、不能结算（`CHANNEL_TAX_RATE_MISSING`）。价内含税不提交税务交易、不冲回。发票契约与诺诺包随 C3-4b，`invoice` 模块随 C3-4c。

**实现（C3-4b，cn-#38）**：契约 `shop-spi-invoice` 1.0——必备开票端口（开蓝票、按请求号查询），可选红冲（全额）与推送端口；开票异步，平台请求号即幂等键，行金额含税、税额照传价内税额。首个接入包 `invoice-nuonuo`（签名自写，不引 SDK）只声明开票、查询与专票：数电红冲与推送的官方字段未确认，红冲在 C3-4c 先转人工。channel-tax 对外加 `InvoiceChannelApi`（渠道错误按结果返回，不抛），中国站 `vsshop.2c` 绑定 `invoice: [nuonuo]`。诺诺 accessToken 30 天限换 50 次，dev 不配诺诺连接，只在中国站 staging / 生产配。

**实现（C3-4c，cn-#39）**：`invoice` 模块（开关 `shop.invoice.enabled`，跟随价内含税站点）。买家按子单申请开票（已付款、未关闭；单位须税号，专票只能单位抬头），子单完成后开蓝票；行金额 = 实付 − 已退，行税额按净额与下单税率重算，运费行税码读运行参数 `invoice.freight-tax-code`（会计确认后配置）。退款或改抬头后先红冲、再按剩余金额重开；同一申请同时最多一张在途记录，一张蓝票最多一张红票。监听器只记状态，定时任务 `invoice.issue` 在事务外提交与查询（服务商按请求号幂等，超时先查后提）。诺诺不支持红冲时转待人工，运营在诺诺后台红冲后经后台回填。开具后最多改一次抬头。页面随 C4-2。售后退款后的对账订阅交易的 OrderRefundRecorded（交易累加行已退之后才发出），不直接订阅 AftersaleRefunded：两者并行消费时，发票会读到退款前的子单而漏掉红冲（C5-2a 演示发现，cn-#53）。

**商家开票（2026-12-29，变更 iteration-5 #1073）**：平台入驻商家的订单由商家自己开票（`invoice_request.seller_id` 有值），平台不调服务商；自营和联营仍由平台开。同一套决策（`InvoicePlan`）不变，只是执行的人不同：
- 该开票时记录停在 `SELLER_TODO`，商家在商家后台“开票”填发票号码、上传 PDF 后变为 `ISSUED`；该红冲时停在 `RED_MANUAL`，商家登记红字发票号码后，还有剩余金额就再出一条新的 `SELLER_TODO`。
- 商家还没开就发生退款或改抬头：旧记录作废（`VOID`），按新金额换一条；商家页面上拿着旧记录提交会提示已变化。
- 已开具的可以再次提交，用来更正填错的号码或文件。PDF 放私有前缀 `seller-invoices/`，买家和商家看到的都是 1 小时有效的地址。

### 5.9 买家账号、登录与小程序鉴权

**现状**：服务端会话（Spring Session + Redis，Cookie `SHOP_SID`，host-only、HttpOnly、SameSite=Lax）+ 双提交 CSRF；验证码登录只有邮箱；第三方登录 GOOGLE / APPLE；`user.phone` 已有（E.164，唯一）。买家没有 Bearer 方式（G2）。

**改造**：
1. **手机号验证码登录**（cn-#12）：`otp_challenge.channel` 加 `SMS`；`/auth/otp/send` 接受 `phone`；中国站 profile 关闭邮箱登录入口（站点参数 `auth.login-methods`）。短信经 channel-messaging 的新接入包 `shop-plugin-messaging-aliyun-sms`（模板短信，签名与模板须在阿里云审核）。限流沿用现有按 IP、手机号、设备的规则，触发人机验证用阿里云验证码或腾讯验证码（新的人机验证提供方，站点参数选择）。
2. **微信登录**（cn-#13，G1）：`user_identity.provider` 加 `WECHAT`，存 `unionid`（主键）与各端 `openid`（小程序、公众号 H5、App 各一个，新表 `user_wechat_openid`）。小程序：`wx.login` 的 code → web-buyer 调微信 `jscode2session` 换 openid / unionid（沿用 Google / Apple 登录的做法：换码在 web-buyer 完成，`OidcClient` 就在 web-buyer，领域模块不直接访问身份提供方；不新增渠道模块）→ 用户模块按 unionid 查找或创建账号；**首次登录要求绑定手机号**（小程序“获取手机号”组件或短信验证码），按手机号合并已有账号。头像昵称用小程序头像昵称填写组件，头像走现有预签名上传。
3. **小程序 / App 鉴权**（cn-#14，G2）：沿用同一套服务端会话，只是会话 ID 从请求头 `X-Session-Token` 读（Spring Session 的 Header 解析器，与 Cookie 解析器并存：有 Cookie 用 Cookie，否则看请求头）。好处：会话列表、远程登出、轮换、过期规则全部沿用；请求头方式不受 CSRF 影响，所以带请求头的请求跳过双提交校验，但**必须**同时带 `X-Client-Type: miniprogram|app`（C3），否则按浏览器处理。登录接口在客户端类型为小程序 / App 时把会话 ID 放在响应体，不种 Cookie。
4. **客户端头**（C3，冻结后）：`X-Client-Type`、`X-App-Version` 写进请求上下文、日志 MDC 与指标标签；版本低于 `client.min-version.<type>` 时返回 426，客户端提示升级。

**验收**：小程序用 unionid 登录、绑定手机号、下单、支付、登出全部设备；同一手机号在 H5 登录看到同一账号；不带 `X-Client-Type` 的请求头会话被拒。

**实现（C2-1，cn-#27）**：站点登录方式 `shop.auth.login-methods`（逗号分隔；美国站 `email-otp,google,apple`，中国站 `phone-otp`），user 模块 `LoginMethods` 一处判定，站点设置接口下发 `loginMethods`、认证接口拒绝未开放的方式（403 `AUTH_LOGIN_METHOD_DISABLED`）。`/auth/otp/send`、`/otp/verify` 接受 `phone`（只在中国站），大陆手机号规范化为 E.164，首次验码即注册（无邮箱、来源 `SMS`）；只有手机号的账号二次验证走短信。短信经通知模板 `AUTH_OTP`（SMS）→ channel-messaging → 新接入包 `shop-plugin-messaging-aliyun-sms`（Dysmsapi `SendSms`，POP 签名 v1），为此消息契约 `SmsMessage` 小版本加模板编码与变量。buyer-web 登录页按 `loginMethods` 显示手机号模式。人机验证提供方（阿里云 / 腾讯验证码）推后；真实发送待阿里云签名与模板审核。

**实现（C2-2，cn-#28）**：微信登录按 unionid 找账号，小程序未绑开放平台拿不到 unionid 时按 `user_wechat_openid`（app_id, openid）找，不造假 unionid，之后拿到再补记；找不到不建号，返回 `PHONE_REQUIRED` 与 10 分钟绑定令牌，`POST /auth/wechat/bind-phone` 用手机号组件 phoneCode（服务端向微信换号，只收 86）或短信验证码，手机号已有账号则合并，否则注册（来源 `WECHAT`）。接口：`POST /auth/wechat/login`（小程序 / App）、`GET /auth/wechat/authorize`、`/callback`（公众号 H5，绑定令牌放会话）。请求头会话由开关 `shop.auth.header-session.enabled` 控制（美国站关、中国站开），判定只有一处（common `ClientHeaders.headerSession`：买家接口、`X-Client-Type` 为 miniprogram / app、不带 `SHOP_SID`）；成立时读 `X-Session-Token`、免双提交 CSRF，登录响应体带 `sessionToken`。客户端头提前到本切片：MDC 与指标标签 `client_type`，`shop.client.min-version.<type>` 配了时缺版本或低于下限 426 `COMMON_CLIENT_UPGRADE_REQUIRED`。不新增 CORS。AppID 与密钥待用户。

**实现（注册登录分离，cn-#97）**：中国站 `shop.auth.login-methods` 为 `password,phone-otp,wechat`。注册 `/auth/register/otp`、`/auth/register`；密码登录 `/auth/password/login`；找回 `/auth/password/reset/otp`、`/auth/password/reset`；设置与修改 `GET`、`PUT /auth/password`。登录短信只发给已注册的手机号，不再“首次验码即注册”（微信首次绑定手机号除外，发码带 `wechatBind`）。密码 8–64 位、同时含字母和数字、拒绝常见密码与手机号；短信按手机号与全站限条数（`user.sms.*`）。只有手机号的账号，新设备登录提醒走站内信。人机验证用阿里云验证码（cn-#98，默认关闭）：开启后网页发短信前必过，同一手机号密码错满 5 次后每次再试也要过。点一次按钮直接弹出滑块、通过后自动继续；手机号不能用时在滑块之前告知，按 IP 与全站限次（`user.phone-precheck.*`），超过后先验证再告知（cn-#155）。短信重发后，同一设备先前未过期的验证码仍可用，每条各限 5 次，用掉一个其余作废（cn-#118）。小程序也可用密码登录：带 `wechatBindToken`，不绑定微信，openid 只记在会话里作本次付款人（cn-#156）。测试账号（cn-#157）用没有分配给运营商的 142 号段，由一次性命令 `test-account` 新建，只能用密码登录；该号段一律不发短信验证码。

**实现（支付宝登录，cn-#122）**：`shop.auth.login-methods` 加 `alipay`，与支付宝支付共用应用与密钥，开关 `shop.alipay-login.enabled` 缺省关。接口在 `/auth/alipay/`：`authorize`、`callback`、`bind-phone`（登录），`link`（已登录买家在账户页绑定，要求 15 分钟内登录过）。支付宝用户标识（open_id，没有时 user_id）存 `user_identity`（`ALIPAY`）；没绑过的先绑手机号：短信验证码，或已有账号的密码（不发短信），已有账号合并，否则注册（来源 `ALIPAY`）。一个支付宝只属于一个账号、一个账号只绑一个支付宝，不自动替换。**只支持电脑浏览器与支付宝 App 内置浏览器**：手机普通浏览器打开授权页，支付宝要求改用 App，回调会落在 App 里而不是原浏览器，所以不显示按钮，仍用密码或短信登录。

**实现（电脑网页微信扫码，cn-#129）**：用微信开放平台“网站应用”，配了 AppID 与密钥才在电脑浏览器显示，配置 `shop.wechat-web-login.*`。接口 `GET /auth/wechat/web/authorize`、`/callback`（登录）与 `/link`（已登录买家绑定，要求 15 分钟内登录过）；没绑过的走 `POST /auth/wechat/bind-phone`，可用短信或已有账号的密码。账号按 unionid 匹配，与小程序共用 `user_identity`（`WECHAT`），所以网站应用与小程序要在同一个开放平台账号下；没有 unionid 按失败处理。解绑微信对各端都生效。

**实现（登录页改版，cn-#143）**：登录、注册、绑定手机号、重置密码共用居中卡片；登录页用“密码登录 / 短信登录”两个页签，微信、支付宝在“其他登录方式”。微信、支付宝与注册、绑定页的“获取验证码”不因没勾选协议而置灰：点了弹出“请先同意协议”，点“同意并继续”才勾选并接着操作，不默认勾选；后端仍按 cn-#63 校验并记录同意。

**实现（指纹 / 面容登录，cn-#152）**：`shop.auth.login-methods` 加 `passkey`，用 WebAuthn 通行密钥（服务端校验用 webauthn4j-core）。只能登录已有账号，不能注册；短信、微信、支付宝、密码登录照旧，是换手机后的找回办法。

- **域名**：`shop.auth.passkey.rp-id`（中国站 `vsshop.cn`，环境变量 `PASSKEY_RP_ID`）与 `shop.auth.passkey.origins`（缺省取 `BUYER_BASE_URL`；裸域名 `https://<rp-id>` 自动加入，因为 `https://vsshop.cn` 直接出页面、不跳 www）。来源须是 https（localhost 除外）且属于该域名，否则整个功能不开放并记告警。`rp-id` 定了不要改：改了之后已开启的设备全部失效。
- **登录**：`POST /auth/passkeys/login/options` 取一次性挑战（5 分钟，绑在 HttpOnly Cookie `SHOP_PK_BIND` 对应的浏览器上），`POST /auth/passkeys/login` 提交结果。必须由设备确认本人（指纹、面容或锁屏密码）；来源、域名、签名、签名计数任一不对，与找不到设备返回同一个错误 `AUTH_PASSKEY_FAILED`。取挑战按 IP 限次（`user.passkey.ip-limit`，缺省每 15 分钟 60 次）。
- **管理**：`GET /auth/passkeys`；开启和删除前先 `POST /verification` 发短信、`POST /verification/confirm` 确认本人，10 分钟内在当前会话有效；`POST /registration/options` 与 `POST /auth/passkeys` 开启，`DELETE /auth/passkeys/{id}` 删除。每账号上限 `user.passkey.max-per-account`，缺省 10。开启和删除都发站内信。
- **数据**：表 `user_passkey`（user 模块）只存公钥、凭证 id、设备名称和时间；指纹、面容数据不出设备。注销账号时删除。
- **认出本机（cn-#171）**：浏览器不让网页查询本机有没有通行密钥，所以在浏览器本地记住在这里开启过或登录成功过的凭证 id，与 `GET /auth/passkeys` 返回的 `credentialId` 比对。认出的标“本机”、不显示开启按钮；账号有设备但认不出本机时，开启按钮用次要样式；扫码用手机确认的登录不算本机。
- **页面**：按钮在浏览器确认本机支持后才显示（不少国内安卓手机浏览器不支持，看不到按钮）；微信内置浏览器先不开放。登录后提示一次，选“开启”或“以后再说”后这台浏览器不再提示；登录、付款、扫码取件页不提示。

### 5.10 前端

**现状**：buyer-web 用 next-intl 4，`SUPPORTED_LOCALES = ["en-US"]`（`src/i18n/config.ts`，须与后端 `shop.i18n.supported-locales` 一致），没有 `[locale]` 路由段；`src/proxy.ts` 负责安全头与支付页严格 CSP（`buildPaymentCsp`，`proxy.ts:54`）；站点设置接口 `GET /api/buyer/v1/site/settings`（`SiteSettingsController`）。

**改造**（cn-#15）：
1. **按部署固定语言**：`SUPPORTED_LOCALES` 与缺省语言改为构建期注入（`SHOP_SITE_LOCALE=zh-CN`），仍是单语言、保住 ISR / CDN 缓存；中国站镜像单独构建前端（后端镜像共用）。新增 `messages/zh-CN.json`，**母语者审校**后上线；后端 `messages_zh_CN.properties` 补买家侧文案（现在只有后台文案）。
2. **站点设置接口加字段**：`currency`、`locale`、`businessZone`、`icpNo`、`psbNo`、`servicePhone`、`serviceHours`、`loginMethods`、`minAmountHints`；页脚显示 ICP 备案号（链接到工信部备案系统）与公安备案号。
3. **CSP**：`buildPaymentCsp` 的放行列表改为来自站点配置（中国站放行微信支付、支付宝收银台域名；美国站不变）。
4. **中国地址表单**、手机号输入、金额显示 ¥（`formatMoney` 已按币种，补测试）。
5. admin-web 只有中文，不改语言；后台随部署各一套（B5）。
6. uxapp：`services` 层已按 `/api/buyer/v1` 适配（POC 13 / 13）；切到中国站后端后补登录（§5.9）、微信支付（§5.6）、地址（§5.5）、发票（§5.8）。

**验收**：中国站页面全中文、抽查 20 条文案无机翻痕迹；美国站构建产物与现在一致（文案快照测试）。

**实现（C1-2，cn-#26）**：站点设置接口已加 `currency`、`locale`、`businessZone`、`country`、`icpNo`、`psbNo`、`servicePhone`、`serviceHours`（后四项为 sys_config `site.icp-no` 等，中国站由 `site-init` 写入）；buyer-web 构建期语言 `SHOP_SITE_LOCALE`（Dockerfile `ARG`，缺省 en-US），`zh-CN.json` 先译全站共用命名空间、其余回退英文；页脚备案号已显示。`loginMethods` 已随 C2-1（cn-#27），`minAmountHints` 与 CSP 随 C3-1，全量中文、母语审校与后端买家中文文案随 C4-2。

**实现（C5-2b，cn-#51）**：staging 走查后补齐按站点显示：站点设置加 `returnWindowDays`（与售后资格判定同源）、`taxInclusive`、`brandWordmark`（`site.brand.wordmark`，中国站先写站点域名）；公告条与政策页退货天数读站点设置（公告条 2026-12-22 起改为只显示 CMS 配置的公告，iteration-5 #1044）；中国站不显示配送邮编、CCPA 收集说明、无障碍声明与“隐私选择”，收集说明链接改到隐私政策；价内含税文案；金额按站点语言格式化。中文政策页、帮助中心与运营主体随 C5-2c。 站点设置接口取不到或字段缺失时，买家站按构建期语言回落：中国站镜像用人民币、上海时区、七天无理由、价内含税与“主体待配置”，不回落美国值（cn-#54）。 结算页分组的发货地按请求语言（“浙江省发货”），价内含税且税额为 0 时结算页、订单详情与收据不显示“销售税”行（cn-#55）。

**实现（站内信中文，cn-#57）**：通知选模板语言按“收件人语言 → 站点语言 → en-US”取第一个有 ACTIVE 版本的，站点语言按部署固定（中国站 zh-CN），账号语言取站点语言；全部 INBOX 模板加 zh-CN 版本；通知变量里代码生成的文字（售后状态、关闭原因、日期等）中国站给中文，金额按金额币种加符号（¥）；券适用范围摘要 `scopeText` 中国站中文。中国站买家只有手机号，不发邮件，邮件模板不加中文。

### 5.11 商品、交易与售后规则

1. **商品**：中国站库直接建中文商品（B7）；类目上配置税收分类编码与税率（§5.8）；合规标记沿用（CPSC、PROP65 类标记在中国站不展示，按站点参数关闭）。导出 / 导入工具：后台导出商品（类目、属性、SKU、图片地址）为 JSON，在另一站导入成草稿，价格与库存不带（cn-#16）。
   **实现（C4-1c，cn-#42）**：后台产品库每个产品可“导出”为 JSON（`product-transfer/v1`），“导入产品”选文件、按来源类目推荐本站类目、填包装尺寸后转成发品文档提交，得到待审核的发品提交（不上架、不带价格库存，本站类目没有的属性列出不带）；接口 `GET /api/admin/v1/product-library/products/{id}/export`、`POST …/import/category-suggestions`、`POST …/import`。按单个产品导出，款的分组不保留。
2. **七天无理由退货**：售后规则配置七天、退货运费按“质量问题卖家付、无理由买家付”；是否支持由发品人按商品选（不预选，cn-#167），不支持只能选法定理由：定制、鲜活易腐、数字化商品、报纸期刊，商品页与结算页明示。
3. **确认收货**（G8）：国内主流做法是买家确认收货，签收后 N 天（缺省 10 天）自动确认。现有子单状态 SHIPPED → COMPLETED 的自动完成规则复用，加买家主动“确认收货”接口；发票（§5.8）与评价邀请挂在确认收货上。
   **实现（C4-1a，cn-#40）**：动作 CONFIRM\_RECEIPT 只在中国站实物子单已发货时出现，有暂停原因（售后、拒付、待安装、物流异常）时不可确认；确认后 complete\_type = BUYER\_CONFIRMED 并发 OrderCompleted。七天无理由复用售后政策（商品 / 类目的无理由天数与“不支持无理由”），site-init 写 7 天、不顺延、签收后 10 天自动确认。
4. **活动详情**（G10）：`GET /api/buyer/v1/promotions/{id}`（规则、满减阶梯、适用商品），两站共用。
   **实现（C4-1b，cn-#41）**：公开接口只给当前生效的活动（其余 404 PROMO\_PROMOTION\_NOT\_FOUND），返回阶梯（按门槛升序）、包邮门槛、赠品、适用范围（品类 / 品牌 / 产品 / 标签与排除项）与“查看适用商品”路径 `/search?promotion={id}`；活动标签文案按站点：中国站“满¥99减¥10”“满¥59包邮”，美国站不变。买家站活动页随 C4-2。
5. 包邮门槛、定价：按 B13 由运营配置，不在代码里。
6. **小程序对接补充接口**（C5-3，cn-#56；两站共用，方案 `docs/plans/miniprogram-api-gaps.md`）：
   - 订单各状态数量：`GET /api/buyer/v1/orders/counts` → `{ waitPay, waitShip, shipped, completed, aftersale, aftersaleInProgress }`（`aftersale` 含已处理完的，`aftersaleInProgress` 只算售后或取消处理中，cn-#130；子单数，与订单列表页签同一套条件；待评价数用 `GET /reviews/pending`）。
   - 资料手机号：`GET /api/buyer/v1/account/profile` 响应带 `phoneMasked`（中国大陆手机号 `138****1234`，其他号码只留末两位，没有为 null）；明文手机号不下发。
   - 站内信：`GET /inbox`、`GET /inbox/unread-count` 可按 `category`（`TRANSACTIONAL` / `MARKETING`）筛选，其他值 400；`GET /inbox/{id}` 取单条，不是本人的或不存在 404，不改已读状态。
   - 券详情与适用商品：`GET /coupons/{couponId}`（本人的券：列表项字段、适用范围摘要、`qualifyingItemsPath` = `/search?coupon={templateId}`）；`GET /catalog/search?coupon={templateId}` 只返回该券适用范围内的商品，响应带 `coupon { id, label }`；草稿或不存在的券模板结果为空，已暂停、已结束的模板仍给范围（已发出的券照常可用）；`promotion` 与 `coupon` 不能同传。
   - 删除订单（iteration-5 #1057）：`POST /orders/{orderNo}/delete`，整张卡片按父单 `POST /orders/parents/{parentOrderNo}/delete`，规则见 06-交易“买家删除订单”。
   - 从微信订单打开（cn-#124）：小程序后台的订单详情路径带的是支付流水号，`GET /orders/by-payment/{txnNo}` 换成本人的父单号与子单号，再打开详情；不属于本人按订单不存在。
   - 微信订单里的商品名（cn-#128）：微信支付下单的 `description` 与发货信息的 `item_desc` 用真实商品名（标题 规格 数量，≤ 120 字，超长写“首个商品 等N种商品”），微信支付账单原样展示；「小程序购物订单」在发货前实测仍显示微信的缺省文案「小程序商品」（2026-12-27，见 `docs/runbook/cn-wechatpay.md`）。
   - 支付宝订单标题（cn-#133）：用同一段商品描述，接入包去掉支付宝不允许的特殊字符、最长 256 字；取不到商品名时用缺省文案加父单号。
   - 微信群群选（cn-#168）：`GET /group-sales/{code}`（一期群选：标题、截止时间、卡片图、1–8 件商品现价与是否有货，第一件是主推；`deliveryModes` 为卖家开放的配送方式 EXPRESS / PICKUP，开放自提时带 `pickupStore`，cn-#169）、`POST /group-sales/{code}/opens`（打开计数）、`GET /group-sales/{code}/purchases`（本群购买记录，不含买家身份）；都不用登录。一个微信群一个分享码；下单走现有结算 `BUY_NOW` 多行，`POST /checkout/sessions/{sid}/submit` 带可选 `groupSaleCode` 归到群，码无效或归因失败不影响下单；选的配送方式不在卖家开放的范围内时拒绝（`GRW_GROUP_SALE_PICKUP_ONLY` / `GRW_GROUP_SALE_EXPRESS_ONLY`）。后台“群选活动”建活动、在浏览器里拼 5:4 卡片图、取每个群的小程序码、按群看打开次数、付款订单与净额。不做成团降价和转发领券，不显示昵称头像（微信规范）。
   - 不提供：拼团、积分、删除消息、性别；头像 2026-12-30 起存服务端（cn-#160），本人可见，后台订单列表给工作人员看（iteration-5 #1076），不给其他买家看。

### 5.12 部署与运维

**改造**（cn-#17）：
1. **阿里云**：ECS（或 ACK，待定）+ RDS MySQL + Redis + OpenSearch（阿里云 OpenSearch 或自建）+ OSS；按现有 compose 形态先上，与美国站 staging 的做法一致。ICP 备案的域名才能解析到境内服务器。
2. **镜像与依赖**：镜像推阿里云容器镜像服务（ACR）；构建在境外完成后推送，或在境内用 Maven / npm 镜像源构建（待实测拉取速度）。
3. **密钥**：中国站凭证放阿里云 KMS 凭据管家，部署脚本按 `secret:` 引用注入成环境变量（与 `SHOP_SECRET_*` 同一约定）；中国站凭证不进美国站的密钥库。
4. **员工登录**：Passport 在境内能否访问待实测；不能访问时中国站用 `STAFF_AUTH_MODE=LOCAL`（邮箱 + 密码 + TOTP）。
5. **观测**：指标已带 `biz` 标签，两套部署各自一套看板；告警发到同一个值班渠道，告警邮件与内部通知走 Amazon SES（内容要求见 §5.13，cn-#106）。
6. **门禁**：新增中国站 profile 的集成测试组（`cn` profile 启动、下单 → 支付 → 发货 → 售后 → 开票），纳入全量门禁。

**实现（C5-1a，cn-#50）**：阿里云就绪前，中国站 staging 临时部署在 m6（用户 2026-12-04 同意）：compose 项目 `shop-cn-staging`，后端 profile 叠加 `cn`，迁移后执行 site-init，只起中国渠道的模拟服务（阿里云短信 aliyun-sms-mock、快递鸟 kdniao-mock、微信支付 wechatpay-mock、支付宝 alipay-mock、诺诺 nuonuo-mock）；部署与 m6 门禁共用一把锁，门禁期间停掉中国站 staging。阿里云环境随 C5-1e。runbook `docs/runbook/cn-staging-m6.md`。

### 5.13 个人信息与合规

- 中国站个人信息（手机号、地址、openid、发票抬头）只存在中国站库，不同步到美国站；美国侧人员不登录中国站后台（B5）。如以后要访问，先做出境合规评估。
- 隐私政策、用户协议、七天无理由规则走 CMS 中文版本；小程序隐私保护指引按微信要求填写。
- 现有约定“日志、事件、链路中不得出现明文个人信息”同样适用，掩码组件补中国手机号与身份证号规则。
- **内部邮件（cn-#106）**：中国站只给员工发邮件（运营通知、系统告警），走境外的 Amazon SES，与美国站共用账号、各用各的 SMTP 凭证。标题与正文不得含买家个人信息（姓名、手机号、地址、邮箱、openid、发票抬头与税号，以及买家填写的原文），只写单号、数量、状态与后台链接，详情登录中国站后台看；新增或修改内部邮件模板、告警规则时按此核对。中国站买家不发邮件；以后要发，另接境内邮件服务，不走 SES。

## 6. 模块与契约变化汇总

| 类型 | 新增 / 变化 |
| --- | --- |
| 新模块 | `invoice`（业务，用户 2026-12-02 批准）；不新增渠道模块：开票经 channel-tax，微信登录换码在 web-buyer，微信支付 / 支付宝经 channel-payment，短信经 channel-messaging，快递鸟经 channel-logistics |
| 契约 | `shop-spi-base` `Address` 加字段（小版本）；`shop-spi-payment` 1.1；`shop-spi-logistics` 1.1；新 `shop-spi-invoice` 1.0 |
| 接入包 | `payment-wechatpay`、`payment-alipay`、`logistics-kdniao`、`messaging-aliyun-sms`、`invoice-nuonuo`、平台默认税 `cn-inclusive`、人机验证（阿里云或腾讯） |
| 模拟服务 | kdniao-mock、nuonuo-mock、wechat-mock（登录与支付回调）、alipay-mock |
| 表（只加） | `geo_region`、`user_wechat_openid`、`invoice_request`、`invoice_record`；`user_address`、`delivery_order`、订单行（价内税额）加列 |
| 配置 | `shop.site.*`（currency、business-zone、hosts、locale）、`shop.biz.site-identity` 显式化、profile `cn` |

## 7. 已确认的新事项（用户 2026-12-02“都按建议”）

| # | 问题 | 决定 |
| --- | --- | --- |
| 1 | 重量尺寸统一改公制存储，还是保持英制、中国站在边界换算 | **保持英制、边界换算**：不碰美国站数据与运费规则，换算集中在一处；以后真要统一再单独做 |
| 2 | 中国站 Web 是否要 PC 端支付（微信 Native 扫码、支付宝电脑网站支付） | **要**：国内 PC 下单仍占一定比例，接入成本低（同一商户号） |
| 3 | 电子发票服务商 | **诺诺**为首选（接口成熟、按张计费），百望备选；签约由你办理 |
| 4 | 短信与人机验证服务商 | **阿里云短信 + 阿里云验证码**：与云厂商一致，签名与模板审核一起办 |
| 5 | 小程序是否要求首次登录必须绑定手机号 | **要**：按手机号合并 H5 与小程序账号，也满足实名类风控；国内主流电商小程序都这样 |
| 6 | 中国站是否提供 AI 功能（客服 AI、选品文案等面向消费者或运营的生成式 AI） | **首期不提供**：现在的 AI 走 Octopus 的美国节点（数据出境），境内对面向公众的生成式 AI 有备案要求，境内可用的模型也要另选。中国站的 ai、analytics、trend、publish 都不绑定，以后单独评估 |
| 7 | 新增业务模块 `invoice`（架构约束变更，类似 ao-#2） | **同意新增**：发票有自己的表、状态与事件，放进交易或资金模块会让它们依赖开票服务；外部开票服务经 channel-tax 接入，不新增渠道模块 |
| 8 | 微信支付没有通用沙箱，是否允许用真实商户号做小额支付验证（CLAUDE.md 约定外部服务只用沙箱或测试模式） | **允许，限中国站 staging、单笔 ≤ 0.10 元、验证后立即全额退款**，每次验证前在对话里确认；其余链路用模拟服务 |
| 9 | 中国实体是一般纳税人还是小规模纳税人（决定价内税率与能开的发票类型） | 请会计确认（**待用户提供**）；设计不写缺省税率，类目上必须配置后才能上架 |
| 10 | 中国站时间表顺延 | “去美国假设”（§3）涉及 300 多处金额调用、120 多个时区写法，D2 没算进去（粗估是中国站后端工作量里最大的一块）。阶段 2 估算从 2027-01→02 改为 **2027-01→03**；中国站上线仍以 ICP 与商户号进度为准 |

## 8. 留给实现者决定

- `SiteContext` 的具体形态（record + Spring Bean，或常量注入）；semgrep 规则按目录收紧的顺序。
- `Money` 混币种运算抛异常的类型与错误码。
- 微信支付 APIv3 的平台证书自动更新方式（用官方 SDK 自带的自动更新，或定时任务）。
- ~~`geo_region` 数据的更新方式~~：按年追加迁移（cn-#107）。
- 微信登录换码的 HTTP 客户端是否与 `OidcClient` 共用基础设施（超时、重试、指标）。

## 9. 实施顺序与验收

用户 2026-12-02 决定：系统未上线前大步改动，能现在做的尽快做，C0 起立即开工（不再等 12-18 冻结）；每片一个 PR，先测试与契约再实现，C0 组仍以“美国站行为不变”为验收底线。

| 组 | 切片 | 内容 | 对美国站 |
| --- | --- | --- | --- |
| C0 去美国假设 | C0-1 | 整体校验（§5.3 第 3 条）+ `shop.biz.site-identity` 显式化与字面量收口 + 根 `2c` 能力绑定下移到 `vsmall.2c`（§5.4 第 1 条） | 不改行为（合并配置前后相同的测试），多一道启动保护 |
| | C0-2 | `Money` 多币种 + `SiteContext.currency` + semgrep 规则（先 common、trade、payment） | 不改行为 |
| | C0-3 | 其余模块迁移 `Money.usd` / `Money.zero()`；物流、税契约按币种 | 不改行为 |
| | C0-4 | 业务日时区站点参数化 | 不改行为 |
| | C0-5 | 地址契约与表加字段、`geo_region`、单位换算工具 | 新字段为空 |
| C1 站点与配置 | C1-1 | Host 校验、profile `cn`、中国站身份种子（停用）、站点初始化命令角色 `site-init` | 不改行为 |
| | C1-2 | 站点设置接口加字段、buyer-web 构建期语言、zh-CN 文案骨架 | 构建产物不变 |
| C2 账号 | C2-1 | 手机号验证码 + 阿里云短信 | 关闭（站点参数） |
| | C2-2 | 微信登录 + 请求头会话 + `X-Client-Type` | Cookie 方式不变 |
| C3 交易渠道 | C3-1 | 支付契约 1.1 + 微信支付包 | TCK 全过 |
| | C3-2 | 支付宝包 | — |
| | C3-3 | 快递鸟包 + 省份运费 + 快递字典 + 小程序发货信息上传 | — |
| | C3-4a / b / c | 价内含税（cn-#37）；发票契约与诺诺包；`invoice` 模块 | — |
| C4 规则与前端 | C4-1 | 确认收货、七天无理由、活动详情、商品导出导入 | 接口新增 |
| | C4-2 | 中国站页面、地址表单、支付页、页脚备案号；文案审校 | — |
| C5 部署 | C5-1 | 阿里云环境、ACR、凭据管家、部署脚本、中国站 staging | — |
| | C5-2 | 中国站 staging 全场景验收（下单、支付、发货、售后、退款、对账、开票，小程序同测） | — |

**整体验收**：美国站全量门禁与 staging 基线不变；中国站 staging 全场景通过（真实商户号小额支付与退款按 §7 第 8 项）；小程序在体验版完成真实交易闭环；ICP、商户号、小程序备案齐全后上线。

## 10. 回写记录

2026-12-02 已回写下列页面（各页加“中国站（未实现）”说明或改相应约定），仓库 `docs/design/` 与 Claude Docs 主文档（总纲下“中国站（vsshop.cn）”分页）同步。

| 页面 | 章节 |
| --- | --- |
| `CLAUDE.md` | 一期架构约束（新增 invoice 模块、channel-tax 兼管电子发票、微信登录换码在 web-buyer）、编码约定（金额多币种、业务日按站点） |
| `ArchitectureRules`、Modulith 校验 | invoice 模块边界；channel-tax 的发票契约只给 invoice 用 |
| `00-总纲.md` | 范围（双站点）、模块调用矩阵（invoice → trade、invoice → channel-tax）、§11 通用约定（金额多币种、业务日按站点） |
| `16-工程与规范/05-商业能力 SPI 与业务身份规范.md` | 编码与继承（`vsshop.2c`）、识别（Host 校验与站点身份）、配置（profile 覆盖、整体校验已实现）、契约版本表 |
| `16-工程与规范/02-API 与鉴权规范.md` | §7 买家鉴权（手机号验证码、微信登录、请求头会话、客户端头） |
| `16-工程与规范/03-买家端前端架构.md` | 按部署固定语言、站点设置字段、CSP 来源 |
| `16-工程与规范/04-非功能与安全基线.md` | 中国站部署、密钥、个人信息境内存储 |
| `01-用户、商家与权限.md` | 登录方式、账号合并规则 |
| `06-交易`、`07-售后`、`08-支付`、`11-履约与物流` | 确认收货、七天无理由、微信支付 / 支付宝、快递鸟、省份运费、中国地址 |
| Roo D2 | 标注 §4.4 的币种工作量已被本文更正 |

**买家视角 review 第一批（2026-12-22，cn-#84）**：中国站网站名称为“共帆优选”（品牌名缺省值，字标仍用站点域名），运营主体与 ICP 备案号经站点信息环境变量写入并在页脚、政策页显示。首页故事区（服饰）只在有服饰类目时显示；“关于”区只在美国站显示；中国站首屏文案不指具体品类（品牌首屏 2026-12-24 起去掉，首页以商品为主，cn-#112；商品卡与版面精致化、第一个 5 件的商品楼层一大四小，cn-#113）。游客购物车的结算按钮写“登录后结算”。列表与搜索里只有一个选项的筛选组不显示。联系页在配置了客服电话时显示电话。客服电话与服务时间只在联系页显示，页脚只留“联系我们”入口与客服邮箱（用户 2026-12-24，cn-#103）。页脚“营业执照”链到主体信息页 `/business-license`，按《网络交易监督管理办法》第十二条公示登载信息（用户 2026-12-25，cn-#114）。
