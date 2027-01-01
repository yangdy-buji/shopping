# 模块总览与依赖关系

> 这份文档回答三个问题：仓库里有哪些模块、每个模块做什么、模块之间谁依赖谁。
> 依赖关系全部从代码核实（2026-12-14，main `f883503`），不是照设计文档抄的：
> Maven 依赖读各模块 `pom.xml`；模块边界读各模块根包的 `package-info.java`（`@ApplicationModule(allowedDependencies = …)`）；
> 实际调用读 `src/main/java` 里跨模块的 `import`。三者对不上的地方在[第 7 节](#7-modulith-允许依赖与实际使用的差异)列出。
> 设计上的模块调用矩阵见 `docs/design/01-总纲/00-总纲.md`；各模块细节以模块自己的 `CLAUDE.md` 为准。
> 各接入包、场景包的作用与启用条件见 [plugins/README.md](../../plugins/README.md) 和 [scenes/README.md](../../scenes/README.md)，这里不再逐个介绍。

## 目录

1. [整体分层](#1-整体分层)
2. [基础库与商业能力 SPI](#2-基础库与商业能力-spi)
3. [业务模块：交易主链](#3-业务模块交易主链)
4. [业务模块：逆向、客服与资金](#4-业务模块逆向客服与资金)
5. [业务模块：AI、增长与 B2B](#5-业务模块ai增长与-b2b)
6. [接口层与外部渠道](#6-接口层与外部渠道)
7. [Modulith 允许依赖与实际使用的差异](#7-modulith-允许依赖与实际使用的差异)
8. [领域事件：谁订阅谁](#8-领域事件谁订阅谁)
9. [边界是怎么守住的](#9-边界是怎么守住的)
10. [怎么更新这份文档](#10-怎么更新这份文档)

---

## 1. 整体分层

后端是一个 Spring Boot 4 + Spring Modulith 模块化单体（JDK 25），根 `pom.xml` 下约 90 个 Maven 模块（含聚合父 pom 和测试用包）。
同一个镜像 `shop-app` 按 profile 以 `web`、`worker`、`migrate`（另有 `site-init`）几种角色运行；美国站、中国站、B2B 站是同一份代码的不同部署或不同接口模块（站点差异由 `SiteContext` 与 profile `cn` 处理）。

下图按层画，箭头表示“依赖 / 调用”。每一层只依赖下面的层，没有向上的依赖。

```mermaid
flowchart TB
    subgraph FE["前端与外部调用方"]
        direction LR
        BW["buyer-web<br/>Next.js 买家站"]
        AW["admin-web<br/>Vite + AntD 管理后台"]
        MP["微信小程序 / App"]
        B2BSITE["B2B 站点<br/>voyageseekllc.com"]
        EXT["外部回调<br/>Stripe / PayPal / EasyPost / 快递鸟 …"]
        AGENTC["发品 Agent / MCP 客户端"]
    end

    subgraph WEB["接口层 web/*"]
        direction LR
        WB["web-buyer<br/>/api/buyer/v1"]
        WA["web-admin<br/>/api/admin/v1"]
        WS["web-seller<br/>/api/seller/v1"]
        WBB["web-b2b<br/>/api/b2b/v1"]
        WO["web-open<br/>/open/…"]
        WH["web-hook<br/>/webhooks/…"]
    end

    subgraph AIG["业务：AI、增长与 B2B"]
        direction LR
        G1["agent · analytics · growth<br/>selection · b2b · chat"]
    end

    subgraph CORE["业务：交易主链与逆向"]
        direction LR
        G2["product · promotion · search · trade<br/>payment · fulfillment · aftersale · cs<br/>settlement · invoice · report"]
    end

    subgraph BASE["业务：基础领域"]
        direction LR
        G3["user · merchant · inventory · supply<br/>notification · platform-config · listing"]
    end

    subgraph CH["外部渠道 channel/*"]
        direction LR
        G4["channel-payment · channel-logistics · channel-tax<br/>channel-messaging · channel-open · channel-ai"]
    end

    subgraph SPI["商业能力 SPI"]
        direction LR
        RT["shop-spi-runtime<br/>SpiInvoker"]
        CT["shop-spi-* 能力契约"]
    end

    subgraph PKG["运行时加载的包（不在平台 classpath）"]
        direction LR
        PL["plugins/ 接入包<br/>Stripe、微信支付、EasyPost、诺诺 …"]
        SC["scenes/ 场景包<br/>大件、礼品、锂电池"]
    end

    subgraph LIB["基础库（所有模块共用）"]
        direction LR
        L1["shop-common-core · shop-common<br/>shop-events · shop-pricing-core"]
    end

    BW --> WB
    MP --> WB
    AW --> WA
    B2BSITE --> WBB
    AGENTC --> WO
    EXT --> WH

    WEB --> AIG
    WEB --> CORE
    WEB --> BASE
    WH --> CH
    AIG --> CORE
    AIG --> BASE
    CORE --> BASE
    CORE --> CH
    BASE --> CH
    AIG --> CH
    CH --> RT
    BASE --> RT
    CORE --> RT
    RT --> CT
    PL -. 实现 .-> CT
    SC -. 实现 .-> CT
    RT -. 从 SHOP_PLUGINS_DIR 加载 .-> PKG
```

各层的职责：

| 层 | 目录 | 职责 |
| --- | --- | --- |
| 前端 | `frontend/buyer-web`、`frontend/admin-web`、`frontend/api-client` | 买家站（Next.js App Router）、管理后台（React + Vite + Ant Design）、由 OpenAPI 快照生成的接口客户端 |
| 接口层 | `web/*` | 只做鉴权、入参校验、限频、幂等与转交，不写业务规则 |
| 业务模块 | `modules/*` | 领域逻辑与数据表；模块之间只经对方的 `api` 包或领域事件交互 |
| 外部渠道 | `channel/*` | 平台侧的渠道编排（路由、降级、熔断、外呼登记、webhook 收件箱）；真正调第三方的代码在接入包里 |
| SPI | `spi/*` | 能力契约（payment、tax、logistics…）与运行时 `SpiInvoker`；按业务身份把调用路由到接入包 |
| 包 | `plugins/*`、`scenes/*` | 接入包（对接第三方服务）与场景包（按商品 / 订单特征插入的业务扩展），打成目录随镜像放到 `/app/plugins`，运行时加载 |
| 基础库 | `common-core`、`common`、`events`、`pricing-core` | 值对象、错误码、幂等、掩码、领域事件契约、计价纯函数 |
| 组装 | `app` | `shop-app`：依赖全部业务、渠道、接口模块，打成一个可部署 jar / 镜像 |

---

## 2. 基础库与商业能力 SPI

### 2.1 基础库

| 模块（artifactId） | 依赖 | 作用 |
| --- | --- | --- |
| `common-core`（shop-common-core） | 无 | 纯 Java 公共类型：`Money`、`Quantity`、`BizException` 与错误码、分页、`DomainEvent`、PII 掩码、`SysConfig` / `FeatureFlags` 接口、单位换算 `Units`、i18n 文案资源 |
| `common`（shop-common） | common-core | 依赖 Spring 的公共组件：事件消费去重 `ConsumedEventGuard`、Redis 幂等、日志掩码、统一错误体等；不属于任何 Modulith 模块，不含业务规则 |
| `events`（shop-events） | common-core | 领域事件契约库，包 `com.yuanyuan.events.{发布模块}`，只有发布模块能构造。单独成库是为了避免“A 调 B、B 又订阅 A 的事件”在 Modulith 里成环 |
| `pricing-core`（shop-pricing-core） | common-core | 计价流水线、最大余数法分摊 `Allocator`、退款计算 `RefundCalculator`、拒付拆分；纯函数，无 Spring |

### 2.2 商业能力 SPI、接入包与场景包

平台调用第三方能力（支付、税、物流、短信、AI…）不直接引第三方 SDK，而是经“契约 + 运行时 + 接入包”三段：

- **契约** `spi/shop-spi-<能力>`：每种能力一个纯 Java 接口包，都只依赖 `shop-spi-base`。
- **运行时** `spi/shop-spi-runtime`：平台使用 SPI 的唯一入口 `SpiInvoker`，负责从包目录加载包、按业务身份与配置路由、超时 / 并发 / 熔断、凭证与令牌、指标与健康检查；基于内部框架 bmf（`com.yuanyuan:bmf`、`bmf-plugin-manager`）。
- **接入包** `plugins/shop-plugin-*`：实现某个契约（契约与 bmf 都是 `provided`），可选依赖公共工具 `shop-plugin-kit`；**不进平台 classpath**，打包后放到 `SHOP_PLUGINS_DIR` 由运行时加载。
- **场景包** `scenes/shop-scene-*`：实现 `shop-spi-scene` 的场景扩展（大件、礼品、锂电池），同样运行时加载。
- **TCK** `spi/shop-spi-tck`：每个包都要继承并通过的契约测试，外加 Maven Enforcer 规则的违规样例（`src/test/enforcer-fixtures/`）。
- **测试包** `spi/test-plugins/*`：只给运行时与 app 测试用的假包，不进镜像。

```mermaid
flowchart BT
    CC["shop-common-core"]
    COM["shop-common"]
    EV["shop-events"]
    PC["shop-pricing-core"]
    COM --> CC
    EV --> CC
    PC --> CC

    BASE["shop-spi-base<br/>业务身份 · 提供方外形 · CallContext"]
    BASE --> CC

    subgraph CONTRACTS["能力契约 shop-spi-*（都只依赖 shop-spi-base）"]
        direction LR
        C1["payment"]
        C2["tax"]
        C3["invoice"]
        C4["logistics"]
        C5["messaging"]
        C6["supply"]
        C7["support"]
        C8["ai"]
        C9["analytics"]
        C10["trend"]
        C11["publish"]
    end
    CONTRACTS --> BASE

    SCENE["shop-spi-scene<br/>场景包外形"]
    SCENE --> BASE
    BMF[("bmf / bmf-plugin-manager<br/>内部插件框架")]
    SCENE --> BMF

    RT["shop-spi-runtime<br/>SpiInvoker"]
    RT --> BASE
    RT --> SCENE
    RT --> COM
    RT --> BMF

    TCK["shop-spi-tck<br/>契约测试"]
    TCK --> CONTRACTS

    KIT["shop-plugin-kit<br/>接入包公共工具"]
    KIT -. provided .-> BASE

    PLUG["plugins/shop-plugin-*<br/>18 个接入包"]
    PLUG -. provided .-> CONTRACTS
    PLUG --> KIT
    PLUG -. test .-> TCK

    SCN["scenes/shop-scene-*<br/>3 个场景包"]
    SCN -. provided .-> SCENE
    SCN -. test .-> TCK

    PLAT["平台模块<br/>channel/* 与部分 modules/*"]
    PLAT --> RT
    PLAT --> CONTRACTS
```

哪些平台模块直接用了哪个契约（pom 编译依赖）：

| 契约 | 平台侧使用方 | 主要接入包（详见 [plugins/README.md](../../plugins/README.md)） |
| --- | --- | --- |
| shop-spi-payment | channel-payment | payment-stripe、payment-paypal、payment-wechatpay、payment-alipay |
| shop-spi-tax / shop-spi-invoice | channel-tax | tax-stripe / invoice-nuonuo |
| shop-spi-logistics | channel-logistics | logistics-easypost、logistics-kdniao |
| shop-spi-instant | channel-logistics | instant-kdniao |
| shop-spi-messaging | channel-messaging | messaging-smtp、messaging-aliyun-sms |
| shop-spi-support | channel-open | support-stub |
| shop-spi-ai | agent、channel-ai | ai-claude |
| shop-spi-supply | supply | supply-cj、supply-manual |
| shop-spi-analytics | analytics | analytics-posthog |
| shop-spi-trend | selection | trend-youtube |
| shop-spi-publish | growth | publish-ayrshare、publish-zernio |

编译依赖 `shop-spi-runtime`（经 `SpiInvoker` 调接入包、扩展点或场景包）的有：全部 6 个渠道模块，业务模块 trade、product、fulfillment、aftersale、notification、supply、agent、analytics、growth、selection，以及 web-admin 与 app。platform-config 只依赖 `shop-spi-base`（业务身份类型）。

---

## 3. 业务模块：交易主链

Modulith 里一共 35 个应用模块（`ModularityTest.EXPECTED_MODULES`）：24 个业务模块、6 个渠道模块、5 个接口模块。模块 id 与目录名相同，只有 `modules/platform-config` 的 id 是 `config`。

### 3.1 各模块作用

| 模块 | 作用 |
| --- | --- |
| `platform-config`（id `config`） | 平台配置：运行参数 `sys_config`、功能开关 `feature_flag`、业务身份树（`BizIdentityApi`）、扩展属性与打标。几乎所有模块都经 `SysConfig` / `FeatureFlags` 接口用到它 |
| `user` | 买家与员工账号、登录（邮箱、Google / Apple、手机验证码、微信）、权限、地址簿、风控、审计、隐私请求与法律保留；员工登录可接 Passport |
| `merchant` | 商家主数据、入驻资料与商家员工（自营 `seller_id = 1`） |
| `inventory` | 按 offer + 仓维护可售 / 预占 / 已扣减 / 残次库存与流水，仓库主数据与选仓规则链，保证不超卖 |
| `supply` | 供应链：供应商与连接、货源商品与绑定、采购单、路由换源、库存成本同步、对账与异常工单；经 shop-spi-supply 调接入包 |
| `product` | 商品：类目、品牌、产品库（款 / 产品 / 规格）、审核、商家商品 offer、价格、评价、合规规则库、发品协议 |
| `promotion` | 营销：优惠券、活动、赠品、渠道券码 |
| `search` | 搜索：OpenSearch 商品索引（事件驱动同步 + 全量重建）、买家搜索与类目列表、首页楼层 CMS |
| `trade` | 交易（含计价）：购物车、结算、下单、订单状态机、计价与计税、订单动作策略 `OrderActionPolicy` |
| `payment` | 支付：支付单、退款、账本、对账、零元单、小程序发货信息上传；经 channel-payment 走各支付渠道 |
| `fulfillment` | 履约：发货单、拆包、选仓、面单与轨迹、签收、上门取件、送装；经 channel-logistics 调物流 |
| `notification` | 通知：邮件 / 短信 / 站内信模板与发送、通知偏好与退订；经 channel-messaging 发出 |
| `listing` | 站内发品助手，目前只有骨架（2 个类），没有对其他模块的调用 |

### 3.2 依赖图（正向交易链）

图中省略了对 `config` 的依赖（太多，且大多经 `SysConfig` / `FeatureFlags` 接口），也省略了对基础库的依赖。

```mermaid
flowchart LR
    subgraph L1["上层"]
        direction TB
        trade["trade<br/>交易"]
        search["search<br/>搜索"]
    end
    subgraph L2["商品与营销"]
        direction TB
        promotion["promotion<br/>营销"]
        product["product<br/>商品"]
    end
    subgraph L3["支付与履约"]
        direction TB
        payment["payment<br/>支付"]
        fulfillment["fulfillment<br/>履约"]
    end
    subgraph L4["基础领域"]
        direction TB
        user["user<br/>用户"]
        merchant["merchant<br/>商家"]
        supply["supply<br/>供应链"]
        inventory["inventory<br/>库存"]
        notification["notification<br/>通知"]
    end
    subgraph CH["外部渠道"]
        direction TB
        cpay["channel-payment"]
        clog["channel-logistics"]
        ctax["channel-tax"]
        cmsg["channel-messaging"]
        copen["channel-open"]
    end

    trade --> product
    trade --> promotion
    trade --> inventory
    trade --> fulfillment
    trade --> payment
    trade --> user
    trade --> notification
    trade --> ctax

    search --> product
    search --> inventory
    search --> promotion

    promotion --> product
    promotion --> user

    product --> inventory
    product --> fulfillment
    product --> supply
    product --> user

    payment --> cpay
    payment --> user

    fulfillment --> inventory
    fulfillment --> supply
    fulfillment --> merchant
    fulfillment --> user
    fulfillment --> clog

    user --> inventory
    user --> notification
    user --> clog
    user --> copen

    supply --> inventory
    notification --> cmsg
```

几处值得注意的方向：

- **trade 是交易主链的汇聚点**：下单与订单处理要调商品、营销、库存（预占）、履约（发货单查询、取消拦截、服务预约）、支付、计税（channel-tax）。
- **product → fulfillment**：商品要读履约类型、配送方、运费模板；履约不反向依赖商品（商品变化经事件通知）。
- **product → supply、fulfillment → supply**：供应商下架 / 成本暂停联动 offer，履约向供应链下采购单；supply 只依赖 inventory（虚拟仓可售数），不依赖商品和履约，只发事件，避免成环。
- **user → inventory**：地址簿校验 ZIP 与州是否一致（读 inventory 的配送区域表）。
- **user → channel-logistics**：地址校验（`AddressVerifier`）。
- **user → notification，notification 不依赖 user**：方向是单向的，user 发验证码、账号通知时调通知模块。

---

## 4. 业务模块：逆向、客服与资金

| 模块 | 作用 |
| --- | --- |
| `aftersale` | 售后：未发货仅退款、已发货仅退款、退货退款、补发；钱货互锁（先锁货再退钱） |
| `cs` | 客服：咨询工单、投诉与纠纷、举报、工单时限与自动分派；经 channel-open 接外部客服工具 |
| `settlement` | 资金与结算：账本凭证、COGS、拒付冲正、结算（二期多商家） |
| `invoice` | 电子发票（中国站）：按子单开蓝票、红冲重开；只依赖 trade 与 channel-tax 的 api，发票服务商经 channel-tax |
| `report` | 统计报表：财务报表与 CSV、金额一致性巡检、钱货互锁巡检、对账汇总。**唯一允许跨模块读表的模块**，只能在 `report.infrastructure.readonly` 包内经只读数据源读 `db/readonly-exceptions.yml` 登记的表 |

```mermaid
flowchart LR
    aftersale["aftersale<br/>售后"]
    cs["cs<br/>客服"]
    settlement["settlement<br/>资金与结算"]
    invoice["invoice<br/>电子发票"]
    report["report<br/>统计报表"]

    subgraph CORE["交易主链（见第 3 节）"]
        direction TB
        trade["trade"]
        payment["payment"]
        fulfillment["fulfillment"]
        promotion["promotion"]
        product["product"]
        inventory["inventory"]
        user["user"]
        notification["notification"]
    end
    ctax["channel-tax"]
    copen["channel-open"]

    aftersale --> trade
    aftersale --> payment
    aftersale --> fulfillment
    aftersale --> promotion
    aftersale --> inventory
    aftersale --> user
    aftersale --> cs

    cs --> trade
    cs --> fulfillment
    cs --> product
    cs --> promotion
    cs --> user
    cs --> notification
    cs --> copen

    settlement --> trade
    invoice --> trade
    invoice --> ctax
    report --> fulfillment
    report -. 只读数据源直接读表 .-> CORE
```

- **aftersale → cs**：售后经 `CsCaseInternalApi` 开系统工单交客服处理；cs 不依赖 aftersale。
- **settlement 只编译依赖 trade**（取订单业务身份）；资金数据主要来自订阅支付、售后、履约、供应链等事件（见第 8 节）。
- **report → fulfillment** 只引用发货单状态的“未出库”集合做库存对账口径，不调用履约接口；其余数据走只读数据源。

---

## 5. 业务模块：AI、增长与 B2B

| 模块 | 作用 |
| --- | --- |
| `agent` | AI 智能体底座：平台唯一 AI 调用入口 `AiModelGateway`（预算、提示词版本、个人信息守卫、审计）、AI 写操作入口 `ActionGateway`、收件箱、只读工具目录、公共素材库与内容红线检查、每日经营摘要、主动巡检。模型经 shop-spi-ai 接入包或 channel-ai（Octopus） |
| `analytics` | 流量分析：触点采集与合并、短链、订单归因、支付后问卷、漏斗事件经 shop-spi-analytics 转发 PostHog |
| `growth` | 引流：社媒账号、活动、帖子创意与各平台变体（AI 生成 + 人工审核）、排期发布（经 shop-spi-publish）、link-in-bio、效果报表 |
| `selection` | 智能选品：热度来源（shop-spi-trend）采集、聚类、货源匹配、打分、AI 报告、一键上架、上架后复盘 |
| `b2b` | B2B 贸易站（voyageseekllc.com）：展示类目与商品内容、站点快照发布、采购商、询盘、商机、知识库 |
| `chat` | 在线聊天：会话、转人工路由、消息、离线邮件、AI 接待、翻译与总结；不依赖 b2b |

```mermaid
flowchart LR
    subgraph TOP["应用"]
        direction TB
        selection["selection<br/>智能选品"]
        b2b["b2b<br/>B2B 贸易站"]
    end
    subgraph MID["能力"]
        direction TB
        growth["growth<br/>引流"]
        chat["chat<br/>在线聊天"]
        agent["agent<br/>AI 智能体"]
        analytics["analytics<br/>流量分析"]
    end
    subgraph CORE["交易主链与逆向（第 3、4 节）"]
        direction TB
        search["search"]
        product["product"]
        promotion["promotion"]
        trade["trade"]
        aftersale["aftersale"]
        cs["cs"]
        payment["payment"]
        settlement["settlement"]
        report["report"]
    end
    subgraph BASE["基础领域"]
        direction TB
        supply["supply"]
        inventory["inventory"]
        user["user"]
        notification["notification"]
    end
    cai["channel-ai<br/>Octopus"]
    copen["channel-open"]

    selection --> agent
    selection --> analytics
    selection --> growth
    selection --> search
    selection --> supply
    selection --> product
    selection --> trade
    selection --> aftersale

    b2b --> agent
    b2b --> chat
    b2b --> product
    b2b --> user
    b2b --> notification
    b2b --> copen

    growth --> agent
    growth --> analytics
    growth --> product
    growth --> inventory
    growth --> promotion

    chat --> agent
    chat --> notification
    chat --> user

    agent --> product
    agent --> trade
    agent --> inventory
    agent --> cs
    agent --> report
    agent --> supply
    agent --> notification
    agent --> user
    agent --> payment
    agent --> aftersale
    agent --> analytics
    agent --> cai

    analytics --> user
    analytics --> trade
    analytics --> settlement
```

- **所有 AI 调用都经 agent**：growth、selection、chat、b2b 要用 AI 一律调 `agent :: api`；`channel-ai` 只允许 agent 使用（ArchUnit 守护），预算、个人信息守卫与审计都在 agent 的网关里。
- **agent 依赖面最广**（12 个模块）：它的只读工具目录与巡检要读订单、商品、库存、工单、报表、支付、售后、流量数据；写操作只经 `ActionGateway` 调对方的 api。
- **b2b → chat，chat 不依赖 b2b**：建会话前的人机验证由 web-b2b 先调 b2b 完成。
- **supply 不依赖 agent**：货源图片经事件 `SourceProductImported` 登记到 agent 的素材库。

---

## 6. 接口层与外部渠道

### 6.1 接口模块

| 模块 | 路径 | 调用方 | 实际依赖的业务模块（代码 import） |
| --- | --- | --- | --- |
| `web-buyer` | `/api/buyer/v1` | buyer-web、小程序、App | user、merchant、product、inventory、search、trade、promotion、payment、aftersale、fulfillment、cs、notification、analytics、growth、invoice（15 个） |
| `web-admin` | `/api/admin/v1` | admin-web | 除 listing 外的全部 23 个业务模块（含 config），另依赖 shop-spi-runtime 看包状态 |
| `web-seller` | `/api/seller/v1` | 商家后台 | merchant、user、notification |
| `web-b2b` | `/api/b2b/v1` | B2B 站点 | b2b、chat、user |
| `web-open` | `/open/…` 与 MCP | 发品 Agent、MCP 客户端 | product、user |
| `web-hook` | `/webhooks/…` | Stripe、PayPal、EasyPost、快递鸟、客服工具、供应商 | channel-payment、channel-logistics、channel-open、supply |

web-admin 几乎依赖所有模块，画成图没有可读性，用上表代替；其余几个接口模块：

```mermaid
flowchart LR
    WS["web-seller"] --> merchant & user & notification
    WBB["web-b2b"] --> b2b & chat & user
    WO["web-open"] --> product & user
    WH["web-hook"] --> cpay["channel-payment"] & clog["channel-logistics"] & copen["channel-open"] & supply
    b2b --> chat
```

web-hook 只把 webhook 交给渠道模块的收件箱（验签、落库、去重），渠道模块再发领域事件（`events.channel.*`），由 payment、fulfillment、cs 订阅；它不直接调支付或履约模块。

### 6.2 外部渠道模块

渠道模块的 Modulith 允许依赖只有 `config :: api`（channel-ai 为空），彼此之间、以及对业务模块都没有依赖。

| 模块 | 作用 | 编译依赖（除 shop-common、shop-events、shop-spi-runtime） | 被谁使用 |
| --- | --- | --- | --- |
| `channel-payment` | 支付渠道编排：路由（按站点币种）、外呼登记、webhook 收件箱、对账开关 | shop-spi-payment | payment、web-hook |
| `channel-logistics` | 物流渠道编排：`ChannelLogisticsApi`、同城即时配送 `InstantDeliveryApi`、地址校验、承运商映射、webhook 收件箱 | shop-spi-logistics、shop-spi-instant | fulfillment、user、web-hook |
| `channel-tax` | 计税门面 `TaxProvider`（引擎选择、降级、冷却期、税务交易表）与电子发票 `InvoiceChannelApi` | shop-spi-tax、shop-spi-invoice、shop-pricing-core | trade、invoice |
| `channel-messaging` | 消息路由 `MessageDispatcher`、指标；B2B 发信可经 Pandora RPC 调 xs 邮件服务 | shop-spi-messaging、xs-api、Pandora starter | notification |
| `channel-open` | 第三方客服工具等 | shop-spi-support | user、cs、b2b、web-hook |
| `channel-ai` | 经 Pandora RPC 调 Octopus 通用补全端口 | shop-spi-ai、octopus-api、Pandora starter（不依赖 shop-events） | 只有 agent |

---

## 7. Modulith 允许依赖与实际使用的差异

`allowedDependencies` 是“允许依赖”，代码可以少用但不能多用。2026-12-14 核对结果：**没有一处代码使用了未允许的依赖**（与 `ModularityTest` 通过一致）；pom 编译依赖与代码 import 一致。允许了但目前代码没用到的（`config :: api` 多数模块都声明了，略去）：

| 模块 | 允许但未使用 |
| --- | --- |
| listing | product、fulfillment（骨架，尚无代码） |
| settlement | payment |
| notification | merchant |
| cs | fulfillment（pom 有，代码未 import） |
| report | user、merchant、channel-messaging |
| web-hook | channel-messaging |
| web-buyer | listing、report、settlement |
| web-admin | listing |
| web-open | aftersale、cs、fulfillment、inventory、listing、merchant、notification、payment、promotion、report、search、settlement、trade |

这些是预留或历史遗留，收紧前先确认设计文档“模块调用矩阵”是否仍需要。

---

## 8. 领域事件：谁订阅谁

除同步调用外，模块之间大量经领域事件协作（Spring Modulith 事件发布登记，与业务同事务落库、失败重试，一期不用 MQ）。事件类都在 `shop-events` 里，所以**订阅事件不构成对发布模块的依赖**，可以反向通知而不成环。下表由各模块 `src/main/java` 对 `com.yuanyuan.events.{发布模块}` 的 import 汇总（含监听器与少量只读引用），权威的事件目录仍以设计文档“系统交互”§5 为准。

| 发布方 | 使用其事件的模块 |
| --- | --- |
| trade | aftersale、analytics、cs、fulfillment、invoice、notification、payment、product、promotion、report、settlement、user |
| payment | aftersale、agent、analytics、fulfillment、notification、settlement、trade、user |
| aftersale | notification、product、promotion、report、settlement、supply、trade、user |
| fulfillment | aftersale、agent、analytics、notification、product、settlement、trade |
| product | agent、b2b、growth、inventory、notification、search、trade |
| inventory | fulfillment、growth、product、search、settlement、user |
| supply | agent、fulfillment、growth、inventory、product、settlement |
| user | cs、fulfillment、notification、payment、product、trade |
| cs | agent、notification、settlement |
| promotion | notification、trade |
| search | config、notification、web-buyer |
| config | product |
| agent | growth、selection |
| b2b / chat | chat / b2b |
| channel.payment / channel.logistics / channel.open | payment / fulfillment / cs |

典型的“同步调用 + 反向事件”组合：trade 同步调 fulfillment、payment，fulfillment 与 payment 再订阅 trade 的 `OrderPaid` 等事件；product 同步调 inventory，inventory 订阅 product 的 offer 变化事件。

---

## 9. 边界是怎么守住的

| 手段 | 位置 | 守什么 |
| --- | --- | --- |
| Spring Modulith verify | `app/src/test/java/com/yuanyuan/ModularityTest.java` | 只能用对方的 `api` 命名接口、只能依赖 `allowedDependencies` 里列的模块、无环；`EXPECTED_MODULES` 锁定 35 个模块（检测策略 `explicitly-annotated`） |
| ArchUnit | `app/src/test/java/com/yuanyuan/ArchitectureRulesTest.java` | 第三方 SDK（Stripe、SMTP、Claude、EasyPost…）不得出现在平台代码；Pandora / RPC 契约只在各自渠道；平台不得引用包里的类；只读数据源只在 report；事件只能由发布模块构造 |
| Maven Enforcer | 各包的 pom、`spi/shop-spi-tck/src/test/enforcer-fixtures/` | 接入包、场景包只能 `provided` 依赖契约与 bmf，不能依赖平台模块、shop-common、shop-spi-runtime |
| 表归属 | `db/table-owners.yml`、`scripts/check-table-owners.py` | 表归属模块，禁止跨模块 join 与外键；report 只读例外登记在 `db/readonly-exceptions.yml` |
| 包 TCK | `spi/shop-spi-tck` | 每个接入包 / 场景包的清单、服务登记、契约覆盖 |

---

## 10. 怎么更新这份文档

新增模块、改 pom 依赖或改 `allowedDependencies` 后，按下面的口径重新核对并更新相应的表和图：

```bash
# 1. Maven 依赖：列出各模块对 com.yuanyuan 内部构件的依赖
find . -name pom.xml -not -path '*/target/*' -not -path '*/node_modules/*' | sort | while read p; do
  echo "== $p"; grep -A1 '<groupId>com.yuanyuan</groupId>' "$p" | grep -o '<artifactId>[^<]*' | sed 's/<artifactId>//' | tr '\n' ' '; echo
done

# 2. Modulith 允许依赖
grep -A30 '@org.springframework.modulith.ApplicationModule' modules/*/src/main/java/com/yuanyuan/*/package-info.java \
  channel/*/src/main/java/com/yuanyuan/channel/*/package-info.java web/*/src/main/java/com/yuanyuan/web/*/package-info.java

# 3. 实际跨模块调用（以 trade 为例）
grep -rhoE '^import com\.yuanyuan\.[a-z]+(\.[a-z]+)?' modules/trade/src/main/java | sort -u
```

图里的箭头只画业务模块之间的编译依赖；对 `config` 与基础库的依赖统一省略。
