# 二期准备评估：商家端拆分、业务事件层、模块拆分

> 迭代 6 切片 6C，2026-11-04，基于 main（308607cc）。数字来自仓库静态统计，方法见文末。设计依据：总纲（§3 调用矩阵、“应用拆分”行）、专题“交易流程事件”、[商家端（二期）](../design/02-角色与交互/03-商家端（二期）.md)。

## 结论

1. **开放入驻时不要同时拆服务。** 多商家要解决的是租户隔离和结算，模块拆分解决的是团队和负载，二者无关。先在单体里上线商家端。
2. **商家端：新增 `web-seller` 接口模块和 `frontend/seller-web`，不从 web-admin 里拆。** 最大的工作不在页面，而是把 web-admin 里写死的自营卖家换成会话里的 seller_id，并证明隔离有效。
3. **业务事件层：继续不做，等第一个外部消费方。** 一期加的两个带令牌事件说明上线前必须用白名单映射，不能直接把领域事件外推。
4. **模块拆分：有信号再拆，顺序先 search，再 notification。report 不像设计写的那样容易拆，交易核心不拆。**

## 1. 现状（实测）

### 模块规模

25 个 Modulith 模块，`ModularityTest` 校验通过（`MODULES.verify()`，7 个用例，2026-11-04 本分支运行）。

| 模块 | Java 文件 | 行数 | 归属表 | 发布事件 |
| --- | --- | --- | --- | --- |
| product | 217 | 21,521 | 38 | 11 |
| trade | 159 | 19,671 | 22 | 12 |
| web-admin | 54 | 14,798 | – | – |
| fulfillment | 112 | 13,188 | 28 | 30 |
| aftersale | 76 | 9,102 | 15 | 5 |
| user | 111 | 9,035 | 26 | 2 |
| web-buyer | 48 | 8,103 | – | – |
| payment | 58 | 7,969 | 16 | 9 |
| cs | 78 | 6,747 | 10 | 6 |
| inventory | 55 | 6,490 | 18 | 5 |
| promotion | 78 | 6,467 | 11 | 6 |
| report | 31 | 4,275 | 6 | 0 |
| search | 31 | 3,079 | 1 | 0 |
| notification | 34 | 2,423 | 6 | 0 |
| settlement | 14 | 1,576 | 3 | 0 |
| merchant | 10 | 338 | 3 | 0 |

合计 217 张表、91 个领域事件。`listing` 只有 2 个文件 9 行（发品实际在 product 内的 listing-protocol），是空模块。

### 同步依赖（实际 import 次数，只算领域与渠道模块）

| 模块 | 实际依赖 |
| --- | --- |
| trade | product 36、fulfillment 18、inventory 16、promotion 14、user 12、channel-tax 9、payment 7 |
| aftersale | fulfillment 25、trade 14、cs 11、payment 8、inventory 7、promotion 5、user 2 |
| cs | user 7、trade 6、product 4、promotion 3、channel-open 2、notification 2 |
| payment | channel-payment 39、user 5 |
| fulfillment | channel-logistics 13、inventory 5、merchant 2 |
| product | user 5、inventory 4、fulfillment 3 |
| promotion | user 4、product 3 |
| search | product 13、inventory 3 |
| user | notification 8、channel-open 1、channel-logistics 1 |
| notification | channel-messaging 10 |
| inventory、merchant、settlement、report | 无（对其他领域模块） |

依赖无环（Modulith 校验）。**被依赖最多的是 product、fulfillment、inventory、user**，所以它们最难拆。

### 调用矩阵与代码的差异（需回写总纲）

`allowedDependencies` 比总纲 §3 表格多出下面这些方向。它们都有变更记录，只是表格本身没更新：

| 方向 | 代码用途 | 总纲表格 |
| --- | --- | --- |
| aftersale → user | RiskApi.refundRisk（iteration-3 #18） | 表格未列，总纲变更节有 |
| cs → notification | 游客工单回执（iteration-4 #304） | 表格未列，总纲变更节有 |
| product → fulfillment | listFreightTemplates（iteration-4 #337） | 表格未列，总纲变更节有，**待用户确认** |
| user → channel-open | 人机验证（iteration-4 #300） | 表格未列，总纲变更节有 |
| product → user | 评价隐私处理器回执与法律保留：`PrivacyTaskApi`、`LegalHoldApi`（iteration-5 #47） | 表格未列，总纲变更节有，**待用户确认** |
| fulfillment → merchant | 核销时校验与读取门店：`MerchantApi`（iteration-5 #9） | 表格未列，总纲变更节有，**待用户确认** |
| payment → user | 支付隐私处理器回执与法律保留：`PrivacyTaskApi`、`LegalHoldApi`（iteration-4 #398，`PaymentPrivacyHandler`，5 处 import 都在这个类） | 表格未列；变更表 #398 明确写了追加依赖且已回写支付、用户、隐私分页，但**总纲变更节没有这条，矩阵变化也没有请用户确认过** |

product → user 与 payment → user 是同一机制（隐私处理器），方向都无环。总纲表格留给统一回写。

**允许但没用到**（可收紧）：search → promotion、notification → merchant、settlement → payment（二期 FundTransferApi 预留）、report → user / merchant / channel-messaging（静态 import 未命中，确认后再收紧）、listing → product / fulfillment。

## 2. 商家端拆分方案

### 设计已有的基础

- 58 张表带 seller_id（`CREATE TABLE` 与 `ALTER` 静态扫描）：fulfillment 14、product 11、inventory 9、promotion 6、trade 6 等。
- `SessionPrincipal.sellerId` 已存在，注释写明“一期员工固定为自营 1”。
- 领域 api 已按 sellerId 收参（如 `SellerFulfillmentApi.listDelayNotices(sellerId, orderNo)`）。
- Stripe PaymentIntent 已带 `transfer_group` = 父单号，为 Connect 分账留了口。

### 真正的缺口

**web-admin 不读会话的 seller_id。** 控制器普遍定义常量 `SELLER = MerchantApi.SELF_SELLER_ID`：`SELF_SELLER` 在 web-admin 的 26 个文件里命中 29 处，settlement 8 处，report 4 处。如果商家端直接复用这些控制器，会看到自营的数据。

这是二期最大的风险：**写漏一处就是跨商家数据泄露。**

### 方案比较

| | A. 新增 web-seller（推荐） | B. web-admin 加角色区分 | C. 独立服务 |
| --- | --- | --- | --- |
| 隔离 | 模块级：只有卖家接口，默认强制 seller_id | 靠每个接口写对 | 进程级 |
| 改动 | 新模块 + 新前端 | 改现有接口，运营与商家逻辑混杂 | 再加远程调用 |
| 复用 | 复用领域 api | 全部复用 | 复用但要拆 |
| 风险 | 重复一部分控制器 | 泄露风险最高 | 运维复杂度上升，一期团队承担不起 |

设计（总纲 §1）也写“二期开放入驻时再拆出商家端”，“web-buyer 与 web-admin 可直接成为独立 BFF”。A 与设计一致，也保留以后变 BFF 的路。

### 分步

| 步骤 | 内容 | 前置 |
| --- | --- | --- |
| 1 | web-admin 去常量：控制器统一取会话 `SessionPrincipal.sellerId`，自营员工仍是 1。**行为不变，可在一期内做完** | 无 |
| 2 | ArchUnit 规则：卖家接口不得引用 `SELF_SELLER_ID`；领域 api 带 sellerId 的方法必须校验归属 | 步骤 1 |
| 3 | 租户隔离回归测试：两个卖家、每个读写接口都测跨租户 404（现有 SecuritySelfCheck 只覆盖买家越权） | 步骤 1 |
| 4 | 新增 web-seller（/api/seller/v1）、商家员工账号与角色（店长、运营、客服、仓库、核销员，见商家端设计）、MFA | 步骤 2、3 |
| 5 | frontend/seller-web：先发品、商品、订单、发货四组页面 | 步骤 4 |
| 6 | 结算：settlement 上线清分、佣金、结算单，Stripe Connect；**单独评估，工作量最大** | 法务、财务 |
| 7 | 入驻审核、保证金、商家规则（如 FTC 通知对商家配送同样适用） | 步骤 6 |

步骤 1–3 不依赖二期决定，**建议上线观察期结束后就做**，越晚常量越多。

### 自营和商家共享时要重新核对的设计

- FTC：商家配送超期 5 天取消已有；商家配送的二次延迟走同一条路（`DelayPolicy`）。
- `report`、`settlement` 的 SELF_SELLER 命中是口径问题，按卖家出报表前要改。
- 通知模板里的公司信息（`site.legal.*`）二期要区分平台与商家。
- BNPL：Affirm 对平台账户条件变差，见 [BNPL 评估](./bnpl.md)。

## 3. 业务事件层

设计（专题“交易流程事件”）：领域事件在同一事务内经 `BizEventMapper` 映射为 biz-events.\*，统一信封、版本化 topic、`BizEventGuard` 去敏，RocketMQ 投递。

### 判断：不做，等触发条件

一期外围（通知、报表、用户生命周期、新客翻转）都在进程内订阅领域事件，运行良好。目前没有外部消费方，建设它只是养一套没人用的基础设施。

**触发条件（任一）：** 第一个进程外消费方（数仓、广告回传、外部商家 webhook）；第一个模块拆出去；商家开放平台要推事件。

### 上线时要注意（实测发现）

1. **必须白名单映射，不能把领域事件原样外推。** 领域事件是内部契约，现在就有不能出进程的字段：
   - `DelayNoticeSent.respondToken`（本切片）与 `ReviewInvitationDue.optOutToken`：能代买家操作的令牌。
   - `PackageLineBrief.unitCost / cost`（#400）：自营成本。
   - 建议 `BizEventGuard` 的校验从“禁止个人信息字段”升级为“只允许登记字段”。
2. **复用 event_publication 作发件箱，先不引入 outbox_event 表和 RocketMQ。** Spring Modulith 的事件外部化已能做提交后投递，设计写的 RocketMQ 与 CLAUDE.md“一期不引入”不冲突但没必要先定。第一个消费方若是单个 webhook，HTTP 投递 + 重试就够。**这与设计的 outbox_event 不同，需要回写时确认。**
3. **消费端幂等要统一。** 现在两种：`consumed_event` 登记（售后等）与按 requestId（通知，#190）。对外要写进契约。
4. **顺序**：设计按 parentOrderNo 分区。进程内事件目前不保证顺序，监听器已按状态判断，可沿用。

### 现在就能做的（不增加运行成本）

- 新增事件继续只放内部 ID（已有约定）。
- 事件带令牌时重写 `toString`（本切片已做 `DelayNoticeSent`；`ReviewInvitationDue` 还没有，**建议补**）。

## 4. 模块拆分评估

### 总体判断

单体目标规模：日单 1000、大促 10 倍（总纲）。这个量不需要拆。**拆分的理由应该是团队或负载的实际信号，不是计划。**

拆分信号（任一，且持续）：

- web 任务 CPU 长期 > 60% 且扩容不再有效。
- 一个模块的发布频率明显被其他模块拖慢，或独立团队 ≥ 2 个。
- 某模块（如搜索重建、报表）影响交易接口 P99。
- 单库写入逼近实例上限。

### 逐模块

| 模块 | 同步入向 | 同步出向 | 事件 | 表 | 难度 | 判断 |
| --- | --- | --- | --- | --- | --- | --- |
| search | web-* | product、inventory（只读） | 订阅 6 | 1 | 低 | **第一个拆**。无事务耦合，已有 OpenSearch 降级；要把全量重建的只读调用改成 HTTP |
| notification | user、cs、web-* | channel-messaging | 订阅约 30，不发布 | 6 | 中 | **第二个**。OTP 是同步链路（user → sendNow），拆后要么留同步调用，要么 OTP 留在单体。`RecipientResolver` 依赖倒置要改远程 |
| report | web-admin | 无 | 订阅 2 | 6 | **高** | **与设计判断不同**。设计把报表列为优先，但它用只读数据源直接读 trade、payment、aftersale、fulfillment、settlement 的表（`ReportReadOnlyIntegrationTest`），拆出去等于读整个主库。先要有只读副本或数仓，**应当排到数仓之后** |
| cs | web-* | trade、fulfillment、user、product、promotion、notification 共 6 个 | 发 6，订阅 2 | 10 | 中高 | 业务独立，但读依赖多。有独立客服团队时再考虑 |
| settlement | 无 | 无（二期 payment） | 订阅 14 | 3 | 中 | 代码小，事件驱动，同步耦合最低。但账务要求可靠投递与顺序，事件外部化后要重新证明借贷平衡。不急 |
| merchant、config | 多 | 无 | – | 3、2 | 低但无收益 | 不拆 |
| product | trade 36、search 13、cs 4、promotion 3 | inventory、fulfillment、user | 发 11 | 38 | 高 | 代码最大、被依赖最多。若要拆，先把只读的 `batchGetOfferSnapshot` 做缓存 |
| fulfillment、aftersale | 彼此及 trade | 见上 | fulfillment 发 30 | 28、15 | 高 | fulfillment 发的事件最多（30），aftersale 订阅其中 14 个。这两个一起动或不动 |
| trade、promotion、inventory、payment | 互相 | – | 见上 | – | **不拆** | 见下 |

### 交易核心为什么不拆

总纲 §3 登记了两个跨模块单事务：提交订单（交易、营销、库存、履约时段）与支付成功后的推进（`fulfill` 在交易支付成功事务内被调用，fulfillment CLAUDE.md）。拆分意味着引入资源台账与补偿（设计的“订单资源 SPI”“废单与资源补偿”），这是业务风险最高的改动，而钱货互锁是“绝不削减”项。

**只有在单库写入确实到上限时才考虑**，届时优先分库分表，而不是拆服务。

### 拆分前置工作（有信号时才做）

| 工作 | 说明 |
| --- | --- |
| api 包序列化审查 | api 的 record 有无 `BigDecimal`、枚举、内部类型，能否走 HTTP；`default` 抛 UnsupportedOperationException 的方法要清掉 |
| 共享 common | shop-common 含 web、认证等，服务间要拆成轻量包 |
| 分布式追踪 | 现有 MDC 需要跨进程传递 |
| 事件外部化 | 见第 3 节 |
| 契约测试 | 现在靠进程内类型保证，拆后要 Pact 或同类 |

### 现在就值得做的小事

1. **回写总纲 §3 表格**（见第 1 节差异），一并确认 product → fulfillment、product → user、fulfillment → merchant、payment → user。
2. **收紧未使用的 allowedDependencies**，让矩阵如实。
3. **处理 listing 空模块**：要么删，要么按设计把站内发品助手放进去。

## 5. 建议的顺序

| 时间 | 事项 | 依赖 |
| --- | --- | --- |
| 上线观察期后 | web-admin 去 SELF_SELLER、隔离规则与回归（§2 步骤 1–3）；回写矩阵 | 无 |
| 决定开放入驻时 | web-seller、seller-web（§2 步骤 4–5） | 产品决定 |
| 入驻前 | 结算与 Stripe Connect | 法务、财务、Stripe |
| 第一个外部消费方出现时 | 业务事件层（§3） | 消费方 |
| 有负载信号时 | 拆 search，再 notification；report 排在数仓之后 | §4 信号 |

## 附：统计方法

- 依赖：各模块 `package-info.java` 的 `allowedDependencies`；实际依赖按 `modules/*/src/main/java` 的 `import com.yuanyuan.{模块}.` 计数（不含测试，不含 config 与 common）。
- 事件：`events/` 下实现 `DomainEvent` 的类，按包归属发布模块（channel 包 5 个未列入上表）。订阅按监听方法的参数类型静态匹配，**用泛型基类或非常规签名的监听器可能漏计**，数字用于判断量级。
- 表：`db/table-owners.yml`。seller_id：迁移里 `CREATE TABLE` / `ALTER TABLE` 的正则扫描，**可能漏改名或动态 SQL**。
- `SELF_SELLER` 命中数是正则计数，含定义与引用，不等于需要改的行数。
- 未跑 Modulith Documenter 出依赖图，未做任何压测；负载判断来自总纲的规模设定，不是实测。
