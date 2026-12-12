# 商业能力 SPI 与业务身份规范

## 总览

结论：以 `../bmf` 为运行时底座做一次改造，把现有的两套机制（标签匹配的扩展点、各渠道模块自己的 provider 表）和三个新子系统各自定义的 SPI 收敛成一套。平台代码只面向「商业能力 SPI」编程；每个实现打成一个独立的业务包，带自己的依赖，用独立类加载器和独立的超时、限流、熔断运行；业务身份决定一次调用用哪个业务包、哪份配置。

术语：

| 名称 | 含义 | 对应产物 |
| --- | --- | --- |
| 平台代码 | shopping 主工程：领域模块、流程编排、数据 | 现有 modules、web-*、app |
| 商业能力 SPI | 对商业过程和要素的抽象：只有接口、标准模型、能力枚举、异常分类 | `shop-spi-base` 与 `shop-spi-<能力>`（契约 jar） |
| 业务包 | 一个 SPI 实现的交付单元：一个 jar 加它私有的依赖 | `shop-plugin-<能力>-<code>` |
| 业务身份 | 对一类业务的抽象，决定用哪些实现与配置，可继承 | 编码如 `dropship.self.vsmall.2c` |
| SPI 运行时 | 加载业务包、按业务身份路由、做隔离与观测 | `shop-spi-runtime`（基于改造后的 bmf） |

所有 SPI 实现的交付单元统称「包」，打包、类加载隔离、故障隔离的方式完全相同，区别只在「按什么被选中」。分三种：

| 类型 | 按什么选中 | 方向 | 例子 | 模块命名 |
| --- | --- | --- | --- | --- |
| 接入包 | 配置里的绑定，或单据上记录的提供方 code | 对接一个外部系统 | Stripe、EasyPost、CJ、Ayrshare、Claude API | `shop-plugin-<能力>-<code>` |
| 业务包 | 业务身份（沿身份树继承） | 纵向：某个商家或某条业务线的定制 | 某入驻商家的下单校验、某商家的发货备注格式（纯计算的定制；要调用平台模块的，如自营直发的履约处理，做成按 `biz:` 条件挂载的平台默认实现，platform-spi #384） | `shop-biz-<身份>` |
| 场景包 | 场景（订单或商品的特征） | 横向：多个业务身份复用 | 礼品单、大件、预售、电子凭证的通用规则 | `shop-scene-<场景>` |

「场景包」对应你说的「产品包」。阿里系的中台框架和 bmf 的文档里都把这一层叫「产品」或「解决方案」；这里建议叫场景包，原因有两个：本系统里「产品」已经指产品库里的产品，再用会混淆；它被选中的依据就是场景，bmf 里对应的注解也叫 `@Scenario`。

场景包的规则：

- **一个场景包围绕一个场景**，包含三样东西：场景的识别规则（什么样的订单或商品算这个场景）、这个场景下各扩展点的实现、可调的参数。
- **由业务身份启用**：业务身份的配置里列出启用哪些场景包，沿身份树继承；子身份可以停用或覆盖参数。没有启用的场景包不参与该身份的任何调用。
- **优先级**：同一个扩展点上，业务包的实现优先于场景包的实现，场景包优先于平台默认实现。
- **冲突检查**：两个场景包在同一个「只取一个结果」的扩展点上都有实现、且可能同时命中时，必须在配置里声明先后；没有声明则启动校验失败。「全部执行」和「归并」类扩展点不受影响，按声明顺序依次执行。
- **现有实现的归属**：现有的大件拆单、礼品单拣货指示、锂电池指示这类按标签匹配的扩展实现，迁移时归入各自的场景包；不属于任何场景的通用规则归入平台默认包。

实现（平台 SPI 计划 R4，变更 platform-spi #260–#268）：

- **工程与清单**：场景包放 `scenes/<模块>`（`shop-scene-<场景>`，父 POM `scenes/pom.xml` 链到 `plugins/pom.xml`，打包、Enforcer、TCK、镜像收集与接入包相同），包 code `scene-<场景>`，类在 `com.yuanyuan.scene.<场景>`。清单分两处：`plugin.properties` 的 `plugin.type=scene`（bmf-repackage 只写固定几项）；场景编码与识别规则（一组匹配表达式，任一成立即命中）由包里唯一的 `ScenePlugin` 子类（新契约模块 `spi/shop-spi-scene`，`com.yuanyuan.spi.scene`）在构造器里声明，实现类继承 `SceneExtension` 并用 `@Extension` 声明条件与优先级。包实现的扩展点接口必须在共享白名单 `com.yuanyuan.spi` 下：`SplitRule`、`PickInstructionExt` 因此搬到 shop-spi-base 的 `com.yuanyuan.spi.ext.trade` / `.fulfillment`。
- **启用**：`shop.biz.identities.<身份>.scenes: [oversize, gift, lithium]`，沿身份树从根到当前身份逐级叠加，`-<场景>` 停用（只影响该身份及其子身份）。这是「配置」一节「列表整体替换」的例外：按每个身份自己写的那一层计算，不用合并后的视图。配置引用了没有加载成功的场景包时启动失败（如锂电池贴标这类合规指示不能悄悄消失）。一期在根身份 `2c` 启用三个场景包。
- **挂载与优先级**：运行时为每个场景包建一个挂在根身份上的 bmf 业务包（与平台默认包同一级），选中按原请求判定：包仍是 ACTIVE、场景在请求的身份上启用、识别规则成立、实现自己的 `@Extension` 条件成立。场景实现整体排在平台默认实现之前（先按 `shop.spi.scene-order` 声明的场景先后，再按 priority）；子身份上的业务包命中时按 bmf「找到即停」，根上的场景与平台实现都不再执行（业务包优先）。不用 bmf 的 `@Scenario`：礼品单靠属性识别，属性不是场景（#251）；且 bmf 找到场景专属实现后不再回落到通用实现，「全部执行」类扩展点会丢掉平台实现。
- **冲突校验**：两个场景包在同一个「取第一个」扩展点上都有实现、在同一业务身份上同时启用、且没有在 `shop.spi.scene-order.<扩展点简名或全名>` 里都列出时，启动失败并指出这两个包、扩展点与身份。
- **现有实现**：大件（拆单 `OversizeSplitRule`、拣货 `OversizeInstruction`）、礼品单（`GiftOrderInstruction`、`GiftSlipInstruction`）、锂电池（`LithiumBatteryInstruction`）移入 `scenes/shop-scene-oversize`、`-gift`、`-lithium`，平台模块里不再有这些实现。

你提的目标与对应手段：

| 目标 | 手段 |
| --- | --- |
| 主从隔离：业务包改动不影响平台主流程 | 平台与业务包只共享契约 jar；构建期校验依赖方向；平台只经统一调用入口调用，不直接注入实现 |
| 业务包之间依赖隔离 | 每个业务包独立类加载器，默认自己的依赖优先，只有契约与 JDK 走共享 |
| 一个业务包有 bug 不拖累别的 | 每个业务包独立的超时、并发上限、熔断与开关；加载失败只标记该包失败 |
| 全链路业务身份统一 | 订单创建时确定业务身份并落库，沿支付、履约、售后、采购、账本、事件、日志传递 |
| 按业务身份指定实现与配置，可继承 | 配置按身份树合并：先找自己，再逐级找父节点；配置源可换成 Nacos |

## 现状盘点

我读了 shopping 的扩展点与渠道代码，以及 bmf 的核心、打包插件和插件管理模块。现状是四种做法并存：

| 机制 | 位置 | 怎么选实现 | 隔离情况 |
| --- | --- | --- | --- |
| 通用扩展点框架 | common-core 的 `@Extension`、`@ExtensionPointSpec`，common 的 `ExtensionExecutor`；8 个扩展点，约 15 个实现 | 匹配表达式：标签、属性、商家、履约类型、能力位 | 实现都在平台模块内；100 毫秒预算只记日志，不会中断慢实现 |
| 渠道 provider | `PaymentProvider`、`LogisticsProvider`、`TaxProvider`、`ChannelProvider`、`SupportProvider` | 各渠道模块自己维护 `Map<code, provider>` | 契约与实现在同一个模块；`stripe-java` 等 SDK 直接在平台 classpath；熔断是每个渠道手写的包装类 |
| 三个新子系统的 SPI（设计稿） | `SupplierProvider`、`TrendSourceProvider`、`PublisherProvider` | 各自的注册表，Spring 自动装配加开关 | 设计了凭证、预算、错误分类，但三处各写一份，仍在同一 classpath |
| bmf | `../bmf` | 先按 bizCode 选业务包，再按场景选实现；可回溯父级 | 可选的插件目录与独立类加载器；无超时、限流、熔断 |

bmf 已经具备的：bizCode 加场景两级路由、父级回溯、五种执行方式、业务包独立 Spring 子上下文、运行时开关、插件打包（`bmf-repackage-maven-plugin`）、插件管理（上传、启用、停用、重载、失败保留旧版本）。

bmf 需要改造的：

| 序号 | 现状 | 问题 | 改造 |
| --- | --- | --- | --- |
| 1 | `BizInstance.getParent()` 去掉最右一段（`mall.flash.daily` 的父级是 `mall.flash`） | 与你要的域名式编码方向相反（`seller1.platform.2c` 的父级应是 `platform.2c`） | 继承方向做成可配置，shopping 用域名式 |
| 2 | 先按 bizCode 精确选中一个业务包，父级回溯只在这个包内进行 | 子身份的业务包没有实现时，找不到父身份业务包里的实现 | 改为沿身份链逐级查找，每一级在所有业务包里找 |
| 3 | 插件类加载器默认父优先，只有声明的隔离包才自己优先 | 忘了声明就会用到平台的版本，隔离不是默认行为 | 改为默认自己优先，共享包用白名单声明 |
| 4 | 实现抛异常会被记录，但没有超时、并发上限、熔断 | 慢实现会占住调用线程 | 运行时统一加超时、隔离舱、熔断 |
| 5 | 只有「按业务身份选实现」一种选法 | 能力提供方还需要「按配置绑定」和「按单据上记录的 code 定向」 | 增加提供方选择器 |
| 6 | 没有按业务身份的配置 | 收款账号这类参数无处放 | 增加按身份树合并的配置与动态刷新 |
| 7 | 未声明场景的实现只匹配「无场景」请求 | 请求一带场景，通用实现就失效，容易踩坑 | 改为：先找场景专属实现，没有再用未声明场景的通用实现 |
| 8 | `BmfInvoker` 全局静态；保留了 Diamond、EagleEye 等历史命名；带 Groovy 脚本执行器 | 不便测试；脚本是代码注入面 | 提供可注入的调用器；脚本执行默认关闭；清理历史命名 |
| 9 | 每次调用重新过滤排序 | 热路径开销 | 按身份、SPI、场景缓存选择结果，业务包或配置变化时失效 |

另外需要验证 bmf 在 JDK 25 与 Spring 7（Spring Boot 4）下能否正常工作，我没有在这次调研里构建运行它（计划任务 P2）。

## 业务身份规范

### 编码与继承

业务身份用域名式编码：小写字母、数字、连字符，点分段，最具体的在最左，根在最右。父身份是去掉最左一段。

```text
2c                              面向消费者（根）
└─ vsmall.2c                    站点 vsmall.cc
   ├─ self.vsmall.2c            自营（seller_id = 1）
   │  ├─ dropship.self.vsmall.2c     供应商直发
   │  ├─ voucher.self.vsmall.2c      服务券
   │  └─ credential.self.vsmall.2c   电子凭证
   └─ s1024.vsmall.2c           二期入驻商家（s + 商家 id）
2b                              面向企业（预留）
```

中国站（2026-12-02 用户批准，23 页）：`2c` 下新增站点 `vsshop.2c`（`self.vsshop.2c` 及 `dropship.` / `voucher.` / `credential.` 子身份），由中国站部署（profile `cn`）使用。为避免中国站继承美国站的提供方，根 `2c` 上的全部能力绑定（tax、messaging、logistics、ai、analytics、trend、publish）下移到 `vsmall.2c`，根只留场景包与平台默认包；站点段由 `shop.biz.site-identity` 决定，不再是常量；启动时校验本站点子树每个可下单身份的支付、物流、税绑定与连接（只校验配置，不含 `2b`，变更 cn-#3、#5、#19；C0-1 已实现：站点身份显式化、字面量收口、根绑定下移、启动校验）。

各段含义固定为：`[业务形态.]商家.站点.模式`。业务形态一段可省略，省略时表示该商家的普通实物业务。

查找规则：找某个 SPI 的实现或某项配置时，从当前身份开始，找不到就找父身份，直到根。例如 `dropship.self.vsmall.2c` 没有定制支付，就用 `vsmall.2c` 上绑定的 Stripe 与 PayPal。

### 身份树只表达一条继承线，交叉维度用场景

一棵树只能有一条继承线。你举的例子里，「2B / 2C」「哪个商家」「实物 / 电子凭证」是三个相互独立的维度：如果都放进树里，「所有商家的电子凭证订单」这类横切规则就没有一个节点可以挂。建议这样分工：

- **业务身份**：回答「这是谁的哪一类生意」，用于选实现、选配置、算账归属。
- **场景**：回答「这一单有什么特征」，如履约类型、是否大件、是否礼品单、是否预售。沿用现有扩展点框架的匹配表达式（标签、属性、能力位），一次调用可以同时命中多个场景。

同一个定制两种方式都能表达时，按这个原则选：只对某个商家或某条业务线生效的，挂在业务身份上；对所有业务线的某类订单都生效的，用场景。电子凭证既可以是自营下的一个身份（`credential.self.vsmall.2c`，有自己的履约实现与配置），其通用规则（如不需要收货地址）也可以用场景 `fulfillment:CREDENTIAL` 表达。

选实现的完整顺序：当前身份下场景专属的实现 → 当前身份下的通用实现 → 父身份下场景专属的实现 → 父身份下的通用实现 → …… → 根 → 平台默认实现。

### 识别

| 阶段 | 依据 | 说明 |
| --- | --- | --- |
| 浏览、加购 | 域名确定站点与模式；商品的商家确定商家段；商品的履约方式确定业务形态段 | 由平台的 `BizIdentityResolver` 统一计算，页面与接口不各算各的 |
| 结算、下单 | 购物车按业务身份分组，一个订单只有一个业务身份 | 现有拆单已按商家与履约类型拆，这里把分组键换成业务身份 |
| 下单后 | 订单上的 `biz_code` | 支付单、履约单、售后单、采购单、账本分录、工单都复制这个字段 |
| 非订单场景 | 实体所属的商家与站点 | 选品候选、帖子、商品 feed 按 `self.vsmall.2c` 这类身份运行 |
| 外部回调 | 回调带来的外部单号 → 本地单据 → `biz_code` | 回调本身不带身份，先查单据再定身份 |

解析规则（`BizIdentityApi.resolve(sellerId, fulfillmentType, shipNodeType)`，平台 SPI 计划 A2，变更 platform-spi #5–#7）：商家段 `seller_id = 1` 为 `self`，其余为 `s<id>`；业务形态段 VOUCHER 为 `voucher`、CREDENTIAL 为 `credential`、发货节点为供应商虚拟仓（`ShipNodeType.SUPPLIER`）时为 `dropship`，券与凭证优先于发货节点，其余（含上门服务）不加段；站点与模式目前固定 `vsmall.2c`。算出的编码未登记时逐级取父编码；命中的身份已停用则拒绝（不越级回落）。下单时交易模块逐子单解析写入 `trade_order.biz_code`；发货节点类型目前传空（拆单结果尚无仓类型，现有仓类型都不加段，结果等价），供应链加供应商仓时补上（变更 platform-spi #10）。

### 全链路传递

- **落库**：`trade_order.biz_code`（下单时写入，之后不变）；下游单据各带一列。现有 `order_type`、`fulfillment_type`、`flow_code` 保留，`flow_code` 改为由业务身份加场景解析得出。
- **事件**：shop-events 的事件统一带 `bizCode` 字段（加在末尾；改动前登记的事件反序列化为空串；只保留规范构造器，不得以空串字面量构造，平台 SPI 计划 A7，变更 platform-spi #60）。**实现现状（变更 platform-spi #33、#66、#68–#74）**：交易、支付、履约、售后、客服的 38 个事件由 A3–A7 加上；其余 35 个履约事件（工单、服务方、券核销、凭证、轨迹与异常、退货件、拦截与延迟）由平台 SPI 计划 A8 补齐（总控 2026-11-18 决定）。履约取值：手里有发货单的取发货单身份，其余按子单号取该子单履约单上的身份（工单表 service_work_order 没有 biz_code 列，取同一子单的履约单；履约不调交易接口，会成环）；与订单无关的服务方资质到期 / 暂停、凭证池告急恒为空串。退货包裹自 A9 起存 `package.biz_code`，买家自寄的身份由售后在 `TrackReturnCommand` 带入，退货件事件从包裹取值（#72）。**A9（用户 2026-11-20 决定补齐，#70–#74）起 shop-events 下全部事件都实现 `BizCoded`**：与订单相关的取单据身份——交易 OrderAdjustmentRefunded、OrderRecallRefundRequired 取子单身份，PaidAfterClosed 取父单公共祖先；库存 ReturnRestocked、AllocationReallocated 由调用方在 `StockApi.RestoreCommand` / `ReallocateCommand` 带入（库存不依赖交易）；营销 CouponReturned 取触发售后单的子单身份（`PromotionCalcApi.RefundNotice.bizCode`，来自 AftersaleRefunded）。恒为空串（发布方传 `BizCoded.NONE`，事件 javadoc 写明原因）：与订单无关的商品、价格、库存水位与价值、营销活动与预算、券发放与到期、用户、配置、CMS、购物车事件；渠道层的支付 / 物流 / 客服工具回调事件（渠道不识别身份，消费方按渠道单号关联到本模块单据后用单据上的身份）；以及发布时没有单据身份的 SubmitAborted（子单未落库）与 ReviewInvitationDue（邀评资格表无身份列、商品模块不能调交易，#74 遗留）。覆盖多个子单的父单级事件（如 `OrderCreated`、`OrderAddressChanged`）取各子单身份的最近公共祖先，逐子单的身份从子单级事件或单据取（平台 SPI 计划 A3，变更 platform-spi #11、#12）。下游按订单号取身份用交易 `OrderBizCodeQueryApi.bizCodesByOrderNos`（单次最多 500 个；子单号返回子单身份，父单号返回同一规则的公共祖先，未知号不返回），售后取订单快照 `getOrderForAftersale` 也带 `bizCode`（平台 SPI 计划 A3b，变更 platform-spi #14）。
- **履约单、发货单、售后单（平台 SPI 计划 A5，变更 platform-spi #30–#36）**：履约取交易建单命令带入的子单身份（`FulfillCommand.bizCode`；履约不能调用交易接口），改派拆单与补发沿用原发货单；售后单取 `getOrderForAftersale` 的身份。存量按单据上已有的 seller_id + 履约类型用与订单相同的规则在迁移里回填（发货单取所属履约单）。履约 9 个、售后 6 个与订单相关的事件带 `bizCode`。
- **结算凭证与客服工单（平台 SPI 计划 A6，变更 platform-spi #45–#54）**：`ledger_journal.biz_code`、`cs_case.biz_code` 取触发事件的 bizCode，没有时按事件或工单上的订单号查交易 `OrderBizCodeQueryApi`；与订单无关的凭证（提现、库存、期初估值）与工单留空；客服 7 个事件末尾加 `bizCode`。
- **调用**：`BizContext`（身份、场景、单据号、链路 id）作为每次 SPI 调用的必传参数，不用线程变量隐式传递。
- **支付单据**（平台 SPI 计划 A4，变更 platform-spi #16–#21）：支付单按父单建，`biz_code` 取父单身份（公共祖先），由交易在发起支付、零元结算与关单时传入；退款单取原支付单；支付事件带的是这个父单级值。支付不能调用交易，存量由交易侧任务推送回填。
- **观测**：日志 MDC、指标标签、链路追踪都带 `bizCode`，报表与告警可以按业务线切分。已落地（平台 SPI 计划 A7，变更 platform-spi #61–#65）：模块事件监听入口按事件的 `bizCode`（`BizCoded`）写 MDC `biz_code`，交易发起支付、取消、关单与履约打单按单据写；下单、关单、支付、退款、打单计数带 `biz` 标签（空为 `unknown`，父单级事件为公共祖先），交易健康看板可按 `biz` 筛选；工作台经营指标可按业务身份筛选（含子身份，本功能上线前的汇总只在不筛选时计入）；结算凭证优先取事件的 `bizCode`，旧事件为空时仍按订单号查。
- **治理**：业务身份是数据，后台维护（编码、名称、父身份、状态）；新增身份不需要发版。停用的身份不能再产生新订单，存量订单照常走完。实现（平台 SPI 计划 R6，变更 platform-spi #276）：后台「平台配置 → 扩展与接入」新增与停用、启用（权限 `biz-identity:manage`，只有管理员）；父身份由编码推出，须已登记且启用；还有启用中的子身份时不能停用（不级联，先停子身份），父身份停用时不能启用子身份；提交后本实例立即生效、其他实例最迟 30 秒。

历史订单回填：按现有的商家与履约类型一次性推算 `biz_code`，写迁移脚本回填。

## SPI 定义规范

### 契约模块

- 每种商业能力一个契约模块 `shop-spi-<能力>`，公共部分在 `shop-spi-base`。契约模块只依赖 JDK 与 `shop-spi-base`，不依赖 Spring、数据库、JSON 库和任何第三方 SDK。
- 契约里只出现四类东西：接口、标准模型（record）、能力枚举、异常分类。标准模型的字段只用 JDK 类型和 `shop-spi-base` 的值对象（Money、Quantity、Address 等）。
- 外部系统的专有概念不进契约。供应商专属字段放 `attributes` 映射，原始报文由平台存档。
- 包名：`shop-spi-base` 用 `com.yuanyuan.spi`，各能力用 `com.yuanyuan.spi.<能力>`（如 `com.yuanyuan.spi.supply`）。运行时的共享白名单按 `com.yuanyuan.spi.` 前缀放行，所以契约类不能放在别的包下。契约模型引用的 Money、Quantity 在 shop-common-core 的 `com.yuanyuan.common` 包，运行时按类共享 `com.yuanyuan.common.Money`、`com.yuanyuan.common.Quantity`（另加 `com.yuanyuan.common.model`），不放行整个 `com.yuanyuan.common`（平台 SPI 计划 R1，变更 platform-spi #3、#208）；`Address` 尚无，由首个需要它的契约补进 `shop-spi-base`。

一期的能力清单：

| 能力 | 契约模块 | 类型 | 现有或已设计的实现 |
| --- | --- | --- | --- |
| 支付 | `shop-spi-payment` | 提供方 | Stripe、PayPal |
| 物流 | `shop-spi-logistics` | 提供方 | EasyPost |
| 税 | `shop-spi-tax` | 提供方 | Stripe Tax |
| 消息 | `shop-spi-messaging` | 提供方 | SES、Twilio |
| 客服工具 | `shop-spi-support` | 提供方 | 通用桩 |
| 人机验证 | —（平台内置，暂不做成 SPI） | — | Cloudflare Turnstile（channel-open `HumanVerificationApi`，只被用户模块风控调用、没有 SDK；需要换供应商如 hCaptcha 时再按波次 5 的做法迁成接入包，平台 SPI 计划 M2-2） |
| 货源 | `shop-spi-supply` | 提供方 | CJ（接入包 supply-cj，平台 SPI S5，platform-spi #364）、人工供应商（supply-manual，S4）。契约 1.1 起加能力 `WALLET_STATEMENT`（余额流水 `PaymentPort.statement`，声明了平台才拉流水与资金对账；CJ 声明，人工不声明、仍按 1.0；平台 SPI S9，platform-spi #904） |
| 热度来源 | `shop-spi-trend` | 提供方 | YouTube（接入包 `trend-youtube`）；网页搜索、站内、人工导入是 selection 模块里的平台默认提供方（经 AI 网关或平台 api，不能做成接入包；平台 SPI X1，platform-spi #600、#611） |
| 社媒发布 | `shop-spi-publish` | 提供方 | 聚合服务 Ayrshare（接入包 `publish-ayrshare`，主用）、Zernio（`publish-zernio`，备用），覆盖 Pinterest、Instagram、Facebook、TikTok；可选端口指标、删帖、账号授权（令牌由聚合服务保管，平台只存账号引用）；平台只经 growth 调用（平台 SPI G3，platform-spi #740–#745）。Pinterest、Meta、TikTok 直连与 Google Merchant 以后再做 |
| AI 模型 | `shop-spi-ai` | 提供方 | Claude API（契约 1.1 起可带服务端工具：网页搜索 / 抓取，结果带引用与次数，按次费用由 agent 网关计；平台 SPI X1-1，platform-spi #602、#603） |
| 分析服务 | `shop-spi-analytics` | 提供方 | PostHog（批量采集 + 可选漏斗查询端口；平台 SPI K2，platform-spi #429） |
| 交易、履约、售后、商品、通知的规则 | `shop-spi-trade` 等，按领域分 | 业务扩展 | 现有 8 个扩展点 |

### 能力提供方的统一外形

供应链设计里的做法（描述、能力声明、可选端口、调用上下文、错误分类）提升为所有提供方的统一外形，三个新子系统不再各写一份。

```java
// shop-spi-base
public interface CapabilityProvider {
    ProviderDescriptor descriptor();          // code、契约版本、声明的能力
    HealthStatus health(CallContext ctx);
}

public record CallContext(
        BizContext biz,                       // 业务身份、场景、单据号、链路 id
        ConnectionRef connection,             // 账号 + 环境；一个提供方可以有多个连接
        CredentialAccessor credentials,       // 凭证由平台从 Secrets Manager 取，业务包不落盘
        TokenCache tokens,                    // 平台提供的共享缓存，多副本不重复换 token
        CallBudget budget,                    // 限流与费用预算
        Map<String, String> settings,         // 按业务身份合并后的配置
        Deadline deadline,                    // 本次调用的截止时间
        Clock clock) {}

// shop-spi-supply（1.1：加能力 WALLET_STATEMENT 与 PaymentPort.statement 缺省方法，platform-spi #904）
@SpiContract(capability = "supply", version = "1.1")
public interface SupplierProvider extends CapabilityProvider {
    SupplyProfile profile();                  // 货源特有的声明
    OrderPort orders();                       // 必须
    default Optional<CatalogPort> catalog() { return Optional.empty(); }
    default Optional<ClaimPort> claims() { return Optional.empty(); }
    // ……完整端口见供应链页「供应商 SPI 设计」；S2 已实现于 spi/shop-spi-supply（platform-spi #306）
}
```

`shop-spi-base` 其余公共类型（A1 落地，变更 platform-spi #2）：

```java
public record BizIdentity(String code) {                 // 正则见上文“编码与继承”，≤ 64 字符
    Optional<BizIdentity> parent();  List<BizIdentity> chain();  boolean isRoot();
}
public record BizContext(BizIdentity identity, Set<String> scenes, String documentNo, String traceId) {}
public record ProviderDescriptor(String code, String name, String contractVersion, Set<String> capabilities) {}
public record HealthStatus(State state /* UP / DEGRADED / DOWN */, String detail, Instant checkedAt) {}
public record ConnectionRef(String connectionId, String accountRef, Environment environment /* SANDBOX / LIVE */) {}
public interface CredentialAccessor { Optional<String> get(String name); default String require(String name); }
public interface TokenCache { String get(String key, Supplier<Token> loader); void invalidate(String key); }
public interface CallBudget { boolean tryAcquire(String operation, long units); void recordCost(String operation, Money cost); }
public record Deadline(Instant at) { Duration remaining(Clock c); boolean isExpired(Clock c); }
public final class SpiException extends RuntimeException { Kind kind(); Optional<String> reasonCode(); Optional<Duration> retryAfter(); }
@interface SpiContract { String capability(); String version(); }
```

规则：

- **能力声明与端口一致**：声明了某项能力就必须提供对应端口，加载时校验，不一致则该业务包加载失败。平台按能力决定界面与流程（如没有「下单后改地址」能力就不显示改址入口）。实现（平台 SPI 计划 R5，变更 platform-spi #234）：在构建期由 TCK 校验，运行时加载时不再重复；「能力 → 端口」的对应由各契约的 TCK 声明（`shop-spi-tck` 的 `ContractSpec`），契约本身不带，见下文「版本与兼容」。
- **胖接口拆端口**：现有 `PaymentProvider` 有十几个方法，可选功能靠默认方法抛异常表达。迁移时拆成收款、退款、拒付、对账、钱包几个端口。
- **写操作都带幂等键**，由平台生成；返回值用密封类型表达结果（已受理、进行中、被拒绝、结果未知），不靠异常表达业务结果。
- **错误统一分类**：`SpiException.Kind` 取自供应链设计的九类（可重试、限流、额度耗尽、鉴权失败、账号冻结、请求非法、业务拒绝、结果未知、不支持），重试、告警、降级由平台按分类处理。
- **业务包无状态**：不建表、不直接连平台数据库、不持有跨调用的可变静态状态。需要续传的状态通过返回值里的 `adapterState` 交给平台保存，下次调用带回。
- **不自建线程与定时任务**：调度由平台负责。
- **Webhook**：统一入口 `/webhooks/<能力>/<提供方 code>/<连接 id>`，平台收原始字节，交给业务包验签与解析，写收件箱后立即应答。

### 业务扩展点的统一外形

沿用现有 `@ExtensionPointSpec` 的做法：执行策略（取第一个、全部执行、归并）和失败策略（拒绝、跳过）声明在扩展点上，调用处不传。新增两项声明：超时时间、是否允许在数据库事务内调用。

```java
@ExtensionPointSpec(policy = ALL, onFailure = REJECT, timeoutMs = 100, inTransaction = true)
public interface OrderSubmitCheckExt extends ExtensionPoint {
    List<Violation> check(BizContext biz, OrderDraft order);
}
```

业务扩展只做内存里的判断与计算。需要调外部系统的定制，定义成能力提供方。

实现（平台 SPI 计划 R3，变更 platform-spi #250–#259）：扩展点声明在 shop-spi-base 的 `com.yuanyuan.spi.ext`（`ExtensionPoint`、`@Extension(point, match, priority)`、`@ExtensionPointSpec(policy, onFailure, timeoutMs = 100, inTransaction = true)`、`ExtensionMatch`、`Capability`）。原 `TagContext` 并入 `BizContext`：场景是 `tag:<标签>`、`denied:<能力>`、`fulfillment:<类型>`、`seller:<商家>`，属性（标签与扩展属性的取值，可能是买家填的自由文本）单列在 `BizContext.attributes`、不进日志与 bmf 选择缓存键，由 `ExtFacts` 组装；匹配表达式增加 `biz:<身份>`（该身份及其子身份）。平台代码经 `ExtensionExecutor`（shop-spi-runtime，内部转调 `SpiInvoker.ext`）调用；平台模块里的实现继承 `PlatformExtension`（bmf `BizExt`），统一注册成挂在根身份 `2c` 上的平台默认包（bmf 业务包名 `platform`）。`inTransaction = true` 的扩展点在调用线程上执行（看得到调用方事务），超时在实现返回后判定；`false` 的在虚拟线程上执行、超时即中断；超时按失败策略处理（拒绝抛「结果未知」，跳过当作没有结果）。业务扩展的调用器关闭 bmf 选择缓存（匹配看属性）。

### 版本与兼容

- 契约用语义化版本。小版本只允许加：新方法必须带默认实现，新能力加枚举值，新字段有默认值。
- 破坏性改动升大版本，新旧契约并存一个过渡期。
- 业务包在清单里声明依赖的契约版本范围，加载时校验，不满足则拒绝加载并告警。
- 每个契约配一套契约测试（TCK），业务包必须继承并通过才能发布。
- 实现（平台 SPI 计划 R5，变更 platform-spi #232–#236）：`spi/shop-spi-tck` 的基类 `PackageTck`，包模块写一个以 `TckTest` 结尾的子类；`plugins/pom.xml` 的 profile 以 test 范围自动加入 TCK，并在 package 之后（integration-test 阶段）只跑 `*TckTest`、读产物目录里的真实清单，包没有 `*TckTest` 时构建失败。检查项：清单（code、版本、类型、契约范围写法、`plugin.jar`）；服务登记的类存在且能无参实例化；恰好一个 `BusinessPlugin` 且名字等于包 code；类都在一个包根 `com.yuanyuan.plugin|scene|testplugin.<名>` 下；类只用 JDK、第三方库、契约（`com.yuanyuan.spi`，运行时与 TCK 除外）、`Money`、`Quantity`、`com.yuanyuan.common.model`、bmf 与自己包根下的类；描述能取到、稳定、同一契约下 code 唯一；实现的每个契约在 `plugin.spiRequires` 里都有范围，契约版本与描述的 `contractVersion` 都在范围内（主版本相同、不高于编译所用的契约）；能力声明与端口一致（按契约 TCK 交出的 `ContractSpec`：声明的能力对应的端口必须提供，提供了的端口必须声明至少一项对应能力，全集之外的能力名失败；没有规格的契约不能声明能力）。不实现任何契约的提供方（模板包的探针）不要求声明契约范围、不能声明能力。

## SPI 调用规范

平台代码只通过运行时提供的调用器使用 SPI，不直接注入任何实现类。

```java
// 能力提供方：按业务身份上的绑定选实现；契约方法以 CallContext 为首参，运行时按选中的提供方与连接组装后交给回调
var result = spi.provider(PaymentProvider.class, biz).call((p, ctx) -> p.payments().create(ctx, cmd));
// 要落单时取回选中的提供方与连接
ProviderResult<PaymentResult> r = spi.provider(PaymentProvider.class, biz).execute((p, ctx) -> p.payments().create(ctx, cmd));

// 已有单据：按单据上记录的 code 与连接定向（退款必须回到当初收款的那一家、那个账号）
spi.provider(PaymentProvider.class, biz).byCode(payOrder.providerCode()).connection(payOrder.connectionId())
   .call((p, ctx) -> p.refunds().refund(ctx, cmd));

// 多个提供方按优先级依次尝试（如货源路由）：结果未知（UNKNOWN_OUTCOME）时不再换下一家
spi.provider(SupplierProvider.class, biz).firstAccepted((p, ctx) -> p.orders().orElseThrow().submit(ctx, po));

// 写本地「已提交」状态前看熔断是否放行（只读）
boolean accepting = spi.isAccepting(PaymentProvider.class, "stripe", connectionId);

// 业务扩展（回调写成调用处直接的 lambda）
List<List<Violation>> v = spi.ext(OrderSubmitCheckExt.class, biz).all(e -> e.check(biz, draft));
```

实现（平台 SPI 计划 R1，变更 platform-spi #200–#205）：回调拿到的 `p` 是运行时的代理，每个契约方法（含端口上的方法）单独经超时、并发上限、熔断（契约方法上的 `@SpiOperation(breaker, breakerGroup, timeoutMs)`）、类加载器切换与指标，回调只执行一次；无参、返回契约里的接口（或其 Optional）的方法是端口取值，直接返回端口的代理。失败一律是 `SpiException`：超时为「结果未知」，熔断打开或并发上限为 `notSent()`（请求没发出，可以安全换家或撤回本地状态）。业务扩展的实现类继承 bmf 的 `BizExt` 并实现扩展点接口（扩展点接口本身只依赖 `shop-spi-base`）。

规则：

- **业务身份必传**。拿不到身份的调用点说明上游漏传，按缺陷处理，不默认成根身份。
- **外部调用不放在数据库事务里**。写库与发起外部调用之间用现有的事件发布登记衔接：事务内落库并登记事件，事务提交后由监听器调用提供方，结果再开新事务写回。
- **选中的提供方要落到单据上**（code 与连接 id）。后续的查询、取消、退款、对账一律按单据定向，不重新路由。
- **降级路径写在平台一侧**：提供方不可用时是排队重试、换下一个提供方、转人工工单还是直接拒绝，由调用点所在的领域模块按能力声明决定。
- **每次调用都有记录**：业务身份、SPI、业务包与版本、连接、耗时、结果分类。指标沿用现有的 `shop.extension.*` 命名并加上业务身份与业务包两个标签。

## 业务包

### 打包与依赖方向

```text
平台代码 ──依赖──▶ shop-spi-*（契约） ◀──依赖── 业务包
   │                                          │
   └── 不依赖任何业务包          不依赖平台代码、不依赖其他业务包
```

一个业务包的产物是一个目录（或同结构的 zip），由改造后的 `bmf-repackage-maven-plugin` 生成：

```text
plugins/
  payment-stripe-1.4.0/
    plugin.properties   # 类型、依赖的契约版本范围、是否关键
    plugin-manifest.json  # code（installId）、版本、jar 清单
    plugin.jar          # 业务包自己的代码
    lib/*.jar           # 私有依赖（如 stripe-java），不进平台 classpath
```

- 业务包的 Maven 模块只允许依赖 `shop-spi-*` 与自己的第三方库。用 Maven Enforcer 与 ArchUnit 在构建期拦截对平台模块和其他业务包的依赖。实现（平台 SPI 计划 R5，变更 platform-spi #230、#236、#238）：`plugins/pom.xml` 的 profile `bmf-plugin-package`（覆盖 `plugins/` 与 `spi/test-plugins/` 的包）里 Enforcer `plugin-dependencies`：非 test 范围（含传递）的 `com.yuanyuan` 依赖只放行 `shop-spi-*`、`shop-common-core`（`shop-spi-base` 带进来的 Money、Quantity）与 `bmf`，另禁 `shop-spi-runtime`、非 test 范围的 `shop-spi-tck`；TCK 再用 ArchUnit 把包的类能用的平台类收窄到共享白名单；平台一侧 app 的 ArchUnit 规则禁止平台类引用 `com.yuanyuan.plugin|scene|testplugin` 下的类。
- 接入包公共库（变更 iteration-5 #843）：接入包之间逐字重复的小工具（连接参数读取、RSA-SHA256 密钥解析与签名验签、按码点截断、HMAC 与常量时间比较）放 `plugins/shop-plugin-kit`（包名 `com.yuanyuan.pluginkit`）。它不是契约、也不是包：只依赖 `shop-spi-base`（provided），不起线程；接入包以普通依赖引用并列进 `privateArtifacts`，**随包私有**打进各包 `lib/`，由包自己的类加载器加载，不进共享白名单、不在平台 classpath 上，所以改它不涉及契约版本，各包可以各带各的版本。Enforcer `plugin-dependencies` 放行 `shop-plugin-kit`；TCK 允许包的类引用 `com.yuanyuan.pluginkit`，但要求包 `lib/` 里带着它的 jar（写成 provided 或漏列 privateArtifacts 会构建失败）；`scripts/collect-plugins.sh` 只收有 `BusinessPlugin` 服务登记的模块；门禁把它当全局改动。契约的类型与各家协议逻辑不进公共库。
- 平台的 `shop-app` 不再把任何实现加进依赖，只在镜像构建时把选定的业务包目录拷进 `/app/plugins`。
- 业务包可以放在主仓库的 `plugins/` 目录下，也可以是独立仓库；两种方式产物相同。一期建议都放主仓库，少一套发布流程。
- 实现（平台 SPI 计划 R2，变更 platform-spi #213–#219）：每个包是 `plugins/<模块>` 下一个 Maven 模块，父 POM `plugins/pom.xml` 配好 `bmf-repackage-maven-plugin` 1.2.0，模块只设 `plugin.code` 并写类型、契约版本范围、是否关键、`privateArtifacts`（第三方库列进它才进 `lib/`）。产物 `target/plugin/<code>-<版本>/`（另有同结构 zip，挂成 `type=zip` 制品，根目录为 `<code>/`）；code 与版本在 `plugin-manifest.json`（bmf 1.2.0 的格式），`plugin.properties` 只放类型、契约范围、是否关键。镜像构建时 `scripts/collect-plugins.sh` 把 `plugins/` 下全部包（有 `BusinessPlugin` 服务登记的模块，公共库 `shop-plugin-kit` 不算）拷进 `/app/plugins`；模板包 `plugins/_template`（code `template`，不实现契约）也进镜像，作为加载链路的探针。平台集成测试以 test 范围依赖包的 zip 并解压后加载。

### 第一层：类加载隔离

- 每个业务包一个类加载器，**默认先从自己的 `plugin.jar` 与 `lib/` 加载**，找不到再问平台。
- **共享白名单**始终从平台加载：JDK、`shop-spi-*`、bmf 的规范包、SLF4J 接口。白名单之外的库（HTTP 客户端、JSON、各家 SDK）每个业务包各带各的，版本互不影响。
- 跨边界传递的对象只能是契约里的类型与 JDK 类型，所以不会出现「同名类被两个加载器各加载一份」导致的类型转换失败。
- 调用期间把线程上下文类加载器切到业务包的加载器，调用结束恢复。
- 业务包需要用 Spring 时，由运行时为它建一个独立的子容器（bmf 已支持），Spring 本身用平台的版本。简单的业务包建议不用 Spring，直接用 `ServiceLoader` 注册。
- 实现（平台 SPI 计划 R1，变更 platform-spi #202、#208）：bmf 插件管理 `self-first`。共享白名单 = bmf 内置（JDK、`com.yuanyuan.bmf`、SLF4J、logback、Spring、`jakarta.annotation` / `inject` / `validation`）加 `com.yuanyuan.spi`、`com.yuanyuan.common.Money`、`com.yuanyuan.common.Quantity`、`com.yuanyuan.common.model`（`shop.spi.shared-packages` 可追加）。包里用 `META-INF/services/com.yuanyuan.spi.CapabilityProvider` 登记提供方；另须有一个 bmf `BusinessPlugin` 服务（插件管理的加载单位，接入包用一个空的子类即可）。

### 第二层：故障隔离

| 手段 | 做法 | 解决什么 |
| --- | --- | --- |
| 超时 | 每个 SPI 方法有超时（契约给默认值，配置可覆盖）；调用跑在业务包自己的执行器上（JDK 25 虚拟线程），超时即中断并按「结果未知」处理 | 慢实现不占住平台的请求线程 |
| 并发上限 | 每个业务包、每个连接一个信号量，满了立即拒绝 | 一个业务包卡住不会耗尽整个应用的资源 |
| 熔断 | 按业务包加连接统计失败率，达到阈值后短路，定时试探恢复；替代现有每个渠道手写的熔断包装类 | 外部故障不反复拖慢主流程 |
| 异常兜底 | 业务包抛出的任何异常（包括类找不到、栈溢出）在运行时边界被捕获并转成 `SpiException` | 平台代码不会收到未知异常 |
| 加载失败不连坐 | 一个业务包加载或初始化失败，只把它标为失败并告警；只有标记为「关键」的业务包（如唯一的支付提供方）失败才阻止应用就绪 | 一个包的问题不让应用起不来 |
| 开关 | 按业务包、按 SPI、按业务身份三个粒度可以随时停用，停用后走父身份的实现或平台默认实现 | 试验性业务出问题时一键撒回 |
| 灰度 | 新版本业务包可以只对某个业务身份或按比例生效 | 允许带着一定风险快速上线验证 |

实现（平台 SPI 计划 R1，变更 platform-spi #204–#207）：

- 超时：提供方操作缺省 `shop.spi.provider-timeout-ms`（30 秒），业务扩展缺省 `shop.spi.extension-timeout-ms`（100 毫秒），契约方法上的 `@SpiOperation(timeoutMs)` 与 `shop.spi.timeout-ms."[接口全名#方法名]"` 覆盖；都必须大于 0（超时同时决定调用在虚拟线程上执行与类加载器切换）。调用方的 MDC 带进调用并加 `bizCode`。
- 并发上限：提供方按「包 code@连接 id」、业务扩展按业务包，缺省 64。
- 熔断：只有声明了 `@SpiOperation(breaker = true)` 的操作经过；名字 `<包 code>[-<分组>][@<非默认连接>]`，沿用 `ChannelCircuitBreaker`、`shop.channel.breaker.*` 配置与 `shop_channel_breaker_*` 指标；计入失败率的是超时、未知错误与可重试 / 结果未知 / 限流 / 鉴权失败。
- 加载失败：只标该包 FAILED（健康检查 `spiPlugins` 可见）；清单 `plugin.critical=true` 的包失败时应用启动失败。
- 开关：按包停用（`SpiPackages.disable`，R6 接后台）；按 SPI、按业务身份停用与灰度尚未实现。

需要说明的限制：同一个 JVM 里做不到完全隔离。业务包把内存吃光、写了不响应中断的死循环、调用 `System.exit`，仍然会影响整个应用。对应做法：

- 上线前的 TCK 加一组「坏行为」检查（禁用 `System.exit`、禁止自建线程、禁止反射访问平台类），用静态扫描拦截。实现（平台 SPI 计划 R5，变更 platform-spi #237）：semgrep 规则 `.semgrep/spi-package-sandbox.yml`（范围是包的 `src/main`：`plugins/`、`scenes/`、`spi/test-plugins/`），四条：`System.exit` / `Runtime.exit` / `halt`；线程、线程池、定时器、`CompletableFuture.*Async`、`parallelStream`、`StructuredTaskScope`；按字面量类名加载 `com.yuanyuan` 下非契约的类；压制访问检查（`setAccessible(true)`、`trySetAccessible`、`privateLookupIn`）。只认字面量类名，第三方库内部的线程不在扫描能力内。
- 调用器设计成位置透明：同一个契约将来可以由另一个进程里的业务包实现（远程代理）。一期不做，等出现不可信或资源消耗大的业务包时再启用，平台调用代码不用改。

### 生命周期

1. **发现**：启动时扫描 `/app/plugins`（环境变量 `SHOP_PLUGINS_DIR`），读清单，校验契约版本范围（清单 `plugin.spiRequires`，如 `shop-spi-payment:[1.0,2.0)`）。
2. **加载**：建类加载器，实例化，校验能力声明与端口一致、code 唯一。（R1 已做：包复制到工作目录后加载、ServiceLoader 实例化、契约版本范围与 code 唯一，变更 platform-spi #207；R5：能力声明与端口一致、「实现的契约必须声明版本范围」在构建期由 TCK 校验，运行时加载不重复，变更 platform-spi #233、#234）
3. **就绪**：健康检查通过后进入可用状态；状态、版本、最近错误在管理后台可见。
4. **运行**：启用、停用、配置变更都不需要重启。

   实现（平台 SPI 计划 R6，变更 platform-spi #270–#279）：后台「平台配置 → 扩展与接入」列出每个包的编码、类型、版本、状态、最近错误（加载或重新启用失败的原因、本实例最近一次调用失败）与本实例近一小时调用量、失败率（业务拒绝不算失败），权限 `spi:read`；启用、停用权限 `spi:manage`（运维与管理员），关键包停用要输入包编码二次确认（停用后健康检查 `spiPlugins` 为 DOWN）。停用清单存 sys_config `spi.packages.disabled`（参数页不列出、不能在那里改），各实例启动时（接请求之前）与之后每 15 秒按它启停本实例的包，处理请求的实例提交后立即对齐，所以重启后保持、其他实例约 15 秒内跟上。停用后提供方调用沿身份链取第一个仍有可用提供方的绑定（单据定向的 `byCode` 仍报不可用），业务扩展沿身份链落到父身份或平台默认包；重新启用用工作目录里已安装的同一版本重新加载。加载失败（FAILED）的包不能在后台启用，修好后随镜像重新发布。
5. **升级**：随镜像发布（R2：镜像构建时收集 `plugins/` 下的包；本机调试可把自己构建的包目录挂到 `/app/plugins`，见 `docs/runbook/spi-plugins.md`）。

**不停机上传与热重载放在二期（已定）。** 一期包随镜像交付、走同一套 CI 门禁，运行时只做启停与配置变更；dev 环境可以开热重载方便调试。二期的规划：

| 项 | 做法 |
| --- | --- |
| 入口 | 只在管理后台提供，需要管理员权限加二次验证；bmf 自带的 HTTP 端口不对外开放 |
| 包的来源 | 只接受 CI 产出并签名的包；上传时校验签名、契约版本范围、TCK 通过记录 |
| 生效方式 | 先在新类加载器里完整加载并做健康检查，通过后原子切换；旧版本处理完在途调用后卸载；失败保留旧版本（bmf 的插件管理模块已具备） |
| 灰度 | 先对指定业务身份或按比例生效，观察指标后全量 |
| 多副本一致 | 包存对象存储，各副本按「包版本清单」拉取；清单变更经配置源下发，保证各副本版本一致 |
| 回滚 | 清单回退到上一版，各副本自动切回 |
| 审计 | 谁在什么时候上传、启用、回滚了哪个版本 |
| 前置条件 | 一期的静态加载稳定运行；包的类加载器卸载经过泄漏测试（反复加载卸载后内存不增长） |

## 配置：业务身份到实现与参数的绑定

每个业务身份可以指定链路上各项能力用哪个业务包、带什么参数。没写的项从父身份继承。

```yaml
shop:
  biz:
    identities:
      2c:
        capabilities:
          tax:       { providers: [stripe-tax], settings: { stripe-tax: { connection: stripe-tax-main } } }   # M4 实际写法
          messaging: { providers: [smtp], settings: { smtp: { connection: smtp-main } } }   # M1 实际写法（SES 经 SMTP 端点；SES API、Twilio 以后各自作为接入包加入）
          logistics: { providers: [easypost], settings: { easypost: { connection: easypost-main } } }      # M3 实际写法
      vsmall.2c:
        capabilities:
          payment:
            providers: [stripe, paypal]
            settings:
              stripe: { connection: stripe-vsmall, statementDescriptor: VSMALL }
          logistics: { provider: easypost, settings: { connection: easypost-main } }
      self.vsmall.2c:
        settings:
          returnAddressId: 1
      dropship.self.vsmall.2c:
        capabilities:
          supply: { providers: [cj, manual], routing: priority }
        # 直发履约处理器是平台默认实现（履约模块 DropshipFulfillmentHandler，@Extension match = "biz:dropship.self.vsmall.2c"），
        # 按 biz: 条件挂载，不经业务包、不在这里配置（平台 SPI S6，platform-spi #384）
      s1024.vsmall.2c:                      # 二期：入驻商家用自己的收款账号
        capabilities:
          payment:
            settings:
              stripe: { connection: stripe-s1024 }

    connections:
      stripe-vsmall: { provider: stripe, environment: PRODUCTION, credentialRef: secret:prod/stripe/vsmall }
      stripe-s1024:  { provider: stripe, environment: PRODUCTION, credentialRef: secret:prod/stripe/s1024 }
```

规则：

- **合并**：从根到当前身份逐层覆盖，按键合并；列表（如 `providers`）整体替换，不做拼接。例外：`scenes` 按每层的增删逐级叠加（`-<场景>` 停用），见「三种包 · 场景包」的实现说明。合并结果在加载时算好并缓存，调用时不再逐层查。
- **收款账号这类敏感信息只写引用**：配置里是连接名与凭证引用，明文在 Secrets Manager，由平台取出后通过 `CredentialAccessor` 交给业务包。
- **校验后生效**：每次变更先整体校验（引用的业务包存在且就绪、连接存在、必填参数齐全、每个可下单的身份都能解析出支付与履约），通过后整体替换；校验失败保留旧配置并告警。
- **留痕**：每次变更记录版本、操作人、前后差异，可回滚到上一版。
- **配置源可换**：运行时只依赖 `BizConfigSource` 接口。一期用现有的配置方式（配置文件加 `sys_config` 表，后台可改）；以后加一个 Nacos 实现，监听变更后走同一套校验与替换流程。配置源本身也是一个 SPI。
- **已下单的订单不受配置变更影响**：订单上已记录选中的提供方与连接，后续操作按单据定向。

实现（平台 SPI 计划 R1，变更 platform-spi #209）：

- 配置键是 `shop.biz.identities`；身份编码带点号，YAML 里写 `"[vsmall.2c]":` 或直接嵌套都可以。`provider: x` 与 `providers: [x]` 等价。
- 连接 `shop.biz.connections.<连接 id>`：`provider`、`environment`（`SANDBOX` / `LIVE`，上面示例的 `PRODUCTION` 在代码里是 `LIVE`）、`credential-ref`、`credentials.<名称>`（多个凭证项时）、`account-ref`、`settings`；提供方的默认连接 `shop.biz.default-connections.<能力>.<code>`。一次调用用的连接：单据定向的 `.connection(id)` → 身份上的 `settings.<code>.connection` → 默认连接 → 隐式连接（id 为提供方 code、沙箱、无凭证）。
- 凭证引用只接受 `env:<变量>`（`env:A|B` 依次回落）与 `secret:<路径>`（一期 Docker 部署由部署脚本把 Secrets Manager 的值注入成环境变量 `SHOP_SECRET_<路径大写>`）。
- 一期配置源是配置文件；`sys_config` 配置源、变更留痕与回滚、「每个可下单身份能解析出支付与履约」的整体校验、按身份停用某个包后续补（R6 只做只读展示与整包启停，配置不在线编辑，变更 platform-spi #279）。
- 后台只读展示（平台 SPI 计划 R6，变更 platform-spi #274）：「扩展与接入 → 业务身份」显示身份树（注册表 `biz_identity`）与每个身份合并后的配置，展开成叶子路径，逐项标出取自哪个身份（本身份或继承自某个祖先），合并规则同运行时。

## 迁移方案与落地计划

### 现有 SPI 怎么迁

| 现有 | 迁移后 | 要点 |
| --- | --- | --- |
| common-core 的 `@Extension`、`@ExtensionPointSpec`、`ExtensionMatch`、`TagContext` | 移入 `shop-spi-base`（`com.yuanyuan.spi.ext`）；`TagContext` 并入 `BizContext` 的场景与属性；匹配表达式增加业务身份条件 `biz:`（R3 已完成） | 8 个扩展点的语义与现有单测保持不变 |
| common 的 `ExtensionExecutor` | 由 `shop-spi-runtime` 取代；过渡期保留同名门面，内部转调新运行时（R3 已完成：门面在 `com.yuanyuan.spi.runtime.ext`，调用点已改传 `BizContext`） | 调用点分批改，改完删门面 |
| 现有 15 个左右扩展实现（大件拆单、锂电池指示等） | 属于某个场景的归入场景包，其余归入「平台默认包」，随平台一起构建，挂在根身份（R3：13 个生产实现已全部注册为平台默认包；R4：大件、礼品、锂电池的 5 个实现移入场景包 `scenes/shop-scene-*`，平台默认包剩 8 个） | 它们是平台通用规则 |
| `PaymentProvider` 与 Stripe、PayPal 实现 | `shop-spi-payment` 加 `shop-plugin-payment-stripe`、`-paypal` | 接口拆端口；`stripe-java` 移出平台 classpath；熔断包装类删除。M5 实现（platform-spi #840–#851）：旧实现曾暂放 `channel-payment-legacy` 并由开关 `spi.cutover.payment` 切换，2026-11-21 由 MC 删除（platform-spi #891–#896，用户决定不等 staging 一周）；接入包的包名为 `com.yuanyuan.plugin.paymentstripe` / `paymentpaypal`（包根按第一段区分） |
| `LogisticsProvider` 与 EasyPost | `shop-spi-logistics` 加 `shop-plugin-logistics-easypost` | 已有能力声明，改动最小。M3 实现（platform-spi #870–#879、#890）：契约 `ShippingProvider`（比价、面单、轨迹、交接、地址校验五个可选端口，webhook 端口必备；寄收件人用 `ShippingParty` 包住 `Address`），领域模块调用的 `ChannelLogisticsApi`、`AddressVerifier` 门面签名不变；不保留旧实现、无切换开关（总控决定 W5-1）；包 code `logistics-easypost`、提供方 code `easypost`（= 熔断名，地址校验分组 `address` 即 `easypost-address`），包名 `com.yuanyuan.plugin.logisticseasypost`；只有比价与购买经熔断，查已购不经熔断；承运商映射表留在平台，每次调用以 `CallContext.settings()["carrier-mapping"]` 下发；地址校验本地桩是平台默认实现；webhook 新路径 `/webhooks/logistics/{code}/{connectionId}`，旧路径是默认连接的别名 |
| `TaxProvider` 与 Stripe Tax | `shop-spi-tax` 加 `shop-plugin-tax-stripe` | 补 `descriptor()`；备用税率表作为平台默认实现保留。M4 实现（platform-spi #820–#829）：契约 `TaxEngineProvider`（计算端口必备、交易端口可选），领域模块调用的 `TaxProvider` 门面签名不变；不保留旧实现、无切换开关（总控决定 W5-1）；包 code `tax-stripe`、提供方 code `stripe-tax`（= 熔断名），包名 `com.yuanyuan.plugin.taxstripe`；备用税率表不经运行时、由平台直接调用（`FallbackTaxEngineProvider`），包被停用、加载失败、熔断打开或引擎不可用时照样收单；绑定写在 `capabilities.tax.providers` 列表（同支付），不是上面示例的 `provider` 单值 |
| `ChannelProvider`（SES、Twilio） | `shop-spi-messaging` 加 `shop-plugin-messaging-smtp` | M1 实现（platform-spi #860–#869）：代码里只有 SMTP 一个供应商（生产经 SES 的 SMTP 端点，dev 为 Mailpit），所以接入包是 SMTP（M1-2）；契约 `MessagingProvider`（邮件、短信两个可选端口，结果 `SendOutcome.Accepted / Rejected`，临时故障抛 `SpiException`），领域模块调用的 `MessageDispatcher` 与 `ChannelProvider` 门面签名不变（`ChannelProvider` 只剩测试替身与平台侧适配器 `MessagingSpiAdapter`）；不保留旧实现、无切换开关（总控决定 W5-1）；包 code `messaging-smtp`、提供方 code `smtp`（= 路由键与发送日志 provider），包名 `com.yuanyuan.plugin.messagingsmtp`；JavaMail（angus-mail、jakarta.mail-api、jakarta.activation-api、angus-activation）是包的私有依赖，平台 classpath 上没有；消息不经熔断；绑定写在根身份 `2c`，连接 `smtp-main` 的取值仍来自 `spring.mail.*`；包被停用或加载失败时发信按临时故障进通知的重投 |
| `SupportProvider` | `shop-spi-support` 加 `shop-plugin-support-stub` | M2 实现（platform-spi #880–#889）：契约 `SupportToolProvider`（webhook 端口必备、工单端口可选，能力 `EXTERNAL_CALLS` 不对应端口、表示真的访问外部），领域模块调用的 `SupportToolApi`、`SupportWebhookApi` 门面签名不变；不保留旧实现、无切换开关（总控决定 W5-1）；接入包 `shop-plugin-support-stub`（包 code `support-stub`、提供方 code `stub`、包名 `com.yuanyuan.plugin.supportstub`，非关键）；库里与对外的 provider 仍是大写 `STUB`，选包时转小写（M2-1）；webhook 新路径 `/webhooks/support/{code}/{连接 id}`，旧路径 `/webhooks/support/{provider}` 是默认连接的别名 |
| 供应链、选品、引流设计里的三套 SPI | 直接按本规范实现，不再各自建注册表 | 模块改名见「子系统联通性评审与优化建议」 |
| 设计里的集成工具包（integration-kit） | 并入 `shop-spi-base`（接口）与 `shop-spi-runtime`（实现） | 凭证、预算、错误分类只有一份 |

### 模块布局

```text
spi/
  shop-spi-base              BizIdentity、BizContext、CallContext、SpiException、注解；值对象 Money、Quantity 取自 shop-common-core
  shop-spi-payment | -logistics | -tax | -messaging | -support | -supply | -trend | -publish | -ai | -trade ...
  shop-spi-tck               各契约的测试套件
  shop-spi-scene             场景包的声明 ScenePlugin 与实现基类 SceneExtension（R4；包以 provided 依赖）
  shop-spi-runtime           基于 bmf：加载、路由、隔离、配置、观测；只有平台依赖它
plugins/
  shop-plugin-payment-stripe | -paypal | shop-plugin-logistics-easypost | shop-plugin-supply-cj | ...
scenes/
  shop-scene-oversize | shop-scene-gift | shop-scene-lithium
```

### 计划

实施顺序、任务卡与验收以 [总控执行计划](../../../plans/platform-spi-master.md) 为准，这里只保留步骤与计划任务的对应关系。

| 步骤 | 内容 | 计划任务 | 说明 |
| --- | --- | --- | --- |
| 1 | `shop-spi-base`；业务身份模型与解析器；订单及下游单据加 `biz_code` 并回填；事件与日志带身份 | A1–A7 | 不改变任何行为。越晚做回填越麻烦，最先做 |
| 2 | bmf 改造（继承方向、跨包查找、类加载、故障隔离、配置、提供方选择器、观测）；`shop-spi-runtime`；JDK 25 与 Spring 7 验证 | P2、B1–B6、R1、R2 | 在 bmf 仓库做，带单测与隔离用例（依赖冲突、超时、加载失败） |
| 3 | 现有 8 个扩展点迁到新运行时；场景包；门禁 | R3–R6 | 现有单测作为回归 |
| 4 | 供应链（CJ、人工）、选品来源、发布、AI 模型按新规范直接实现成接入包 | S、X、G、N 各泳道 | 新代码没有迁移成本，也是对运行时最好的验证 |
| 5 | 消息、客服工具、物流、税迁移 | M1–M4 | 先迁风险低的 |
| 6 | 支付迁移 | M5 | 放在渠道迁移的最后；2026-11-15 决定在上线前完成；M5 已于 2026-11-18 合并，切回开关与旧实现在 2026-11-21 由 MC 删除（用户决定提前，上线前出问题用回退 PR 或热修） |
| 7 | Nacos 配置源、不停机上传、进程外的包 | Z1–Z3 | 二期，只出设计 |

### 已确认的事项

- [x] 履约形态按「身份加场景」分工，横向复用的规则做成场景包（2026-11-14）。
- [x] 生产环境不停机上传放在二期，本页已给规划（2026-11-14）。
- [x] 实施顺序：先做订单加 `biz_code`（2026-11-14）；改动现有链路的工作（含支付迁移）全部在上线前完成（2026-11-15，取代此前「支付迁移避开上线窗口」的安排）。
- [x] 业务身份的分段（`[业务形态.]商家.站点.模式`）与初始身份树按本页执行（2026-11-15）。
- [x] bmf 保持独立仓库，经 Maven 远程仓库版本化发布（2026-11-15）。
