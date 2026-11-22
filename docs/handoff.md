# 交接说明：一期现状与需要你推进的事项（2026-11-15 更新）

**结论：一期范围内能在内部完成的功能都已合并，main 与 dev 为最新合并（以 `~/.config/yuanyuan/dev.releases` 为准；staging 为 `967cfb0`，每周四发布）。上线卡在外部条件和你的决定，不卡在开发。** 计划上线日 2027-01-04。

> 仓库已从 yangdy-buji/shopping 迁到 **voyageseekllc/shopping**（remote `github`），PR 编号从 #1 重新开始。下文 PR 号都标明仓库：旧仓库写“旧 #135”，新仓库写“新 #1”。

## 平台 SPI 计划进度（`docs/plans/platform-spi-master.md`）

设计变更 `docs/design-changes/platform-spi.md`；bmf 的改动见 `~/works/bmf/CHANGELOG.md`。

**当前进度**

- **AGW 选品与引流接入动作网关**（2026-11-21，设计变更 platform-spi #536–#544，PR #140）：「通过并上架」、复盘采纳下架、帖子提交审核与审核通过、恢复可售的重新排期、发布失败提示都经动作网关与「待我处理」（`listing.publish` / `listing.delist` / `post.publish` / `post.resume` 为 L1，`post.variant.retry` 为 L0 只建议；`listing.retitle` 已登记）。sys_config 三项上限迁到策略 limits（`perDay` 3、`maxStockCap` 50、`perProductPerWeek` 1）。**开关 `agent.gateway` 关闭时（dev / 生产缺省）一键上架按钮置灰、采纳下架与帖子提交审核会提示网关未开启**——要用这些功能须先在后台功能开关里打开 `agent.gateway`。
  - 复盘采纳「调整」（改标题 / 主图）也经收件箱（用户 2026-11-21 决定，X4 `adjustSubmitsEditSuggestion` 断言按批准改，#538）。
  - **复演提示**：之前 G2–G4、X3、X4 的 dev 核对脚本（`~/.cache/shop-spi/tmp/{G2,G3,G4}/devcheck.py` 等）直接调提交审核 / 一键上架 / 采纳下架，现在须先打开 `agent.gateway`，且提交后要在「待我处理」批准（帖子页「审核通过」即批准同一条目）。仓库内 `scripts/` 的演示与 E2E 脚本不调这些接口。
  - **遗留（给 AI1）**：在「待我处理」驳回帖子审核后帖子仍停在审核中，需到帖子页驳回再重新提交（收件箱没有驳回事件，#544）。
  - **dev 核对（`fc5d320`，2026-11-21，脚本 `~/.cache/shop-spi/tmp/AGW/devcheck.py`，日志同目录 `devcheck4.log`）**：迁移 9396、9397 已执行，策略表 7 条（`listing.publish` `{"perDay": 3, "maxStockCap": 50}`、`listing.retitle` `{"perProductPerWeek": 1}`，`post.publish` 等为 `{}`）。临时打开 `agent.gateway`，结束已恢复为关闭。①选品：先按 X3 核对的办法导入「crew socks」「desk lamp」两条线索、重跑当天流水线（规则聚类，cj-mock 出 CJP-SOCK-003 / CJP-LAMP-001 两个候选；CJP-MUG-002 已在 11-20 上架，不再进今日推荐）；候选 2124327298557444097「通过并上架」→ 返回 PENDING、无决定，收件箱出 `listing.publish` L1，工作台显示待批准且不可再决定；批准后写 LIST 决定并启动七步流程，**网关部分 7 / 7 通过**。流程停在 LISTING_SUBMIT（`FIELD_REQUIRED attributes.capacity_cups`、`IMAGE_FETCH_FAILED`）是核对数据所致：脚本给袜子套了第一个叶子类目（杯类）且 cj-mock 图片地址不可取，与网关无关，上架后半段已由 X3 核对覆盖。②引流：帖子提交审核 → IN_REVIEW，收件箱出 `post.publish` L1、批准前无发布任务；批准后 SCHEDULED、1 条发布任务，**6 / 6 通过**（帖子 2124327508213919746 等三条为核对数据）。参数 `selection.supplier-ids` 临时指向 CJ 供应商，结束已恢复为空。
- **N3 第一批读工具与经营日报**（2026-11-21，设计变更 platform-spi #550–#559，PR #138）：agent 新增只读工具目录 `ReadToolRegistry`（唯一出口，统一脱敏）与七个工具 `orders.get / orders.search / products.get / inventory.get / cases.get / cases.search / reports.dashboard`，只经各模块 api（Modulith + ArchUnit `AgentReadToolArchitectureTest`），输出不含姓名、联系方式、街道、城市、卡信息（`AgentReadToolsIntegrationTest` 逐类断言）；工单文本标 tainted。每日经营摘要邮件 `agent.daily-digest`（worker，洛杉矶 07:00，前一业务日：销售、订单、退款、支付成功率、库存预警、未结供应链异常、待我处理、AI 动作执行情况），数字来自报表等接口，AI 解读另开 `agent.daily-digest.ai`，数字对不上即丢弃；两个开关默认关。
  - **需要你确认**：①收件人（N3-1）：现按本地角色取持有 `agent:inbox`（或 `*`）的员工；**切换到 Passport 后本地角色表冻结**，须在 sys_config `agent.daily-digest.recipients` 填员工 id 名单（#558）；②生产是否打开日报（`agent.daily-digest`），以及 Claude key 到位后是否打开 AI 解读（`agent.daily-digest.ai` + `agent.ai`）。
  - **待 Claude API 到位后复演**：dev 打开两个开关与 `agent.ai`，看一封真实解读邮件，核对数字与后台工作台一致（目前对桩通过）。
  - **dev 核对（`7a0e20e`，2026-11-21，脚本 `~/.cache/shop-spi/tmp/N3/devcheck.py`，日志同目录 `devcheck-7a0e20e.log`）**：临时打开 `agent.daily-digest`，后台手动执行 `agent.daily-digest`，Mailpit 收到「VS Mall daily summary for 2026-11-20」（发给 admin@example.test 等持有 agent:inbox / * 的员工）：GMV $1,548.00、支付单 50、退款 $1,505.59 与后台工作台 2026-11-20 当日点逐项一致；低库存 1,048 行、未结供应链异常 1、AI 收件箱与动作均 0；AI 解读关闭，正文为「No AI commentary this time」。**核对结束开关已恢复关闭**（生产与 dev 默认关）。低库存样例按库存行列出，同一 offer 多仓会重复出现。
  - **给 AI1**：编排时用 `ReadToolRegistry.forRole(角色)` 给模型工具定义、`run(...)` 取结果；读了 `tainted` 工具输出的任务提交动作须 `taintedInput = true`；新工具输出 record 只放白名单字段并登记到 `ReadToolService.ROLE_TOOLS`；没关联订单的工单文本里的人名识别不了（#553）。
- **A9 补齐剩余事件与包裹的 bizCode**（2026-11-20，设计变更 platform-spi #71–#74，PR #132）：#69 `package` 加 `biz_code`（V202612229383），售后在 `TrackReturnCommand` 带入原子单身份，买家自寄无面单的退货件事件现在带原订单身份；#70 `events/` 下其余 41 个事件全部实现 `BizCoded`（交易 3、库存 2、营销 1 取单据身份；与订单无关的 31 个与发布时没有单据身份的 4 个传 `BizCoded.NONE`）。遗留：ReviewInvitationDue 要带身份需给邀评资格表加列（#74，请总控确认是否做）；买家自寄无面单的存量退货包裹回填不到（身份在售后表）。另修 `FulfillmentAftersaleBizCodeIntegrationTest` 轨迹用例的偶发失败（轨迹点背靠背发布被乱序消费，改为逐点等待；断言未改；锁下连跑 5 / 5，#75）。**dev 核对（`ea4a5b3`，2026-11-21）**：迁移 9383 已执行；`package` 出库 368 行、退货 108 行已回填 biz_code，剩 12 行空串全是买家自寄无面单的存量退货包裹（order_no 为售后单号，按设计不回填）；合并后新建包裹无空值，新登记的 ReturnShipmentScanned / Exception 带 `self.vsmall.2c`。演示（`--fast-label`）：合并前 `b5abcf6` 基线 reverse 46 / 46、gap 74 / 75（INR 8.4「订单已退金额」取到 0.00，属异步时序，A9 之前即有）；合并后 reverse 46 / 46、gap 75 / 75 全过（日志 `~/.cache/shop-spi/logs/a9-*`）。
- **A9 补齐剩余事件与包裹的 bizCode**（2026-11-20，设计变更 platform-spi #71–#74，PR #132）：#69 `package` 加 `biz_code`（V202612229383），售后在 `TrackReturnCommand` 带入原子单身份，买家自寄无面单的退货件事件现在带原订单身份；#70 `events/` 下其余 41 个事件全部实现 `BizCoded`（交易 3、库存 2、营销 1 取单据身份；与订单无关的 31 个与发布时没有单据身份的 4 个传 `BizCoded.NONE`）。遗留：ReviewInvitationDue 要带身份需给邀评资格表加列（#74，请总控确认是否做）；买家自寄无面单的存量退货包裹回填不到（身份在售后表）。dev 演示：合并前基线见下，合并后结果待补。
- **S10 供应商下架 / 成本暂停联动 offer**（2026-11-21，设计变更 platform-spi #317–#319，PR #134）：供应商下架货源或成本涨幅超 `supply.cost.pause-threshold` 时，供应链在同一收件事务里停掉该货源（虚拟仓清零；同仓有备用绑定按备用货源重算；成本暂停的绑定 `hold_reason = COST_PAUSED`，之后库存推送不写入），商品模块订阅两个事件，没有其他可售来源（自营仓、其他虚拟仓、备用绑定）的 offer 下架（`offer.off_shelf_reason`），成本暂停开供应链异常工单 COST_PAUSED（成本变化、现价、建议价）。恢复不自动上架：工单「重试」恢复货源与可售，运营再沿现有上架接口重新上架。开关 `supply.offer-sync` 默认关。**上线前配置**：生产与 `supply.sync` 一起打开 `supply.offer-sync`。**遗留**：后台商品页暂不显示下架原因码（要改 OpenAPI 与前端）；供应链页「毛利低于底线也暂停」未做（随 `pricing.adjust`）。
  - **dev 核对（`7a0e20e`，2026-11-21，日志 `~/.cache/shop-spi/logs/s10-devcheck-7a0e20e.log`）**：`scripts/demo/platform-spi/supply_offer_sync.py` 19 / 19 通过，dev 上 `supply.offer-sync` 已打开并保持。复用 S5 的 CJ 供应商 cj-main，目录入库 cj-mock 货源 CJP-LAMP-001，两个新商品各绑一个变体、只在虚拟仓有货（可售 54）并自动上架；①cj-mock `/_mock/variants/CJV-LAMP-B/delist` 推 VARIANT DELETE → 变体 DELISTED、虚拟仓 0、offer OFF_SHELF（SUPPLIER_DELISTED）；②`/_mock/variants/CJV-LAMP-W/price` 6.40 → 7.68（+20%）→ 绑定 COST_PAUSED、虚拟仓 0、offer OFF_SHELF（SUPPLIER_COST_PAUSED）、COST_PAUSED 工单写「cost 6.40 -> 7.68」与「price 29.00, suggested 34.99, taken off shelf」→ 后台处理「重试」后暂停解除、offer 仍为 OFF_SHELF（不自动上架）→ 运营上架成功、原因码清空。收尾复原 cj-mock 价格、重新入库货源、下架本次商品。买家不能下单由集成测试覆盖（脚本不建买家）。
- **A8 其余事件补 bizCode**（2026-11-20，设计变更 platform-spi #68–#70，PR #126）：#66 清单的 35 个履约事件（工单、服务方、券、凭证、轨迹与异常、退货件、拦截与延迟）末尾带 `bizCode`；取值为发货单或该子单履约单上的身份（工单表不加列；履约不能调交易 api，与任务原话“经交易 api 取”不同，#68）；服务方与凭证池告急与订单无关恒为空串。**遗留，请总控确认**：#69 买家自寄且无预付面单的退货件事件身份为空串（补齐需加列或改售后调用点）；#70 交易 OrderAdjustmentRefunded / OrderRecallRefundRequired / PaidAfterClosed / SubmitAborted 等不在 #66 清单的事件仍不带 bizCode，是否另立任务。**dev 核对（daa859c，2026-11-20）**：`scripts/demo/e2e/gap_flows.py --fast-label` 75 / 75、`reverse_flows.py --fast-label` 46 / 46，与合并前基线（a722378，同日：75 / 75、46 / 46）一致（日志 `~/.cache/shop-spi/logs/a8-gap_flows-daa859c.log`、`a8-reverse_flows-daa859c.log`，基线 `a8-base-*-a722378.log`）；演示期间新登记的 ShipmentPickedUp 10、InterceptResult 2、ReturnShipmentScanned 2、ReturnShipmentException 2 条事件全部带 `"bizCode":"self.vsmall.2c"`、无空值（只读查询 EVENT_PUBLICATION）。
- **GATE3 集成测试共享 Redis**（2026-11-19，PR #121，设计变更 platform-spi #388）：全量门禁 backend-verify 连续三次因 Testcontainers「Timed out waiting for container port to open」各挂一个类（Colima ssh 端口转发在大量临时端口下不稳）。app 测试的 Redis 改为整个 JVM 一个容器、每个上下文一个独立 database（`SharedContainers.redis()`，76 个类机械替换，断言未改）；Risk、RedisManagedMode、RedisSlow / RedisDownAtStartup 仍独占。所有共享容器加启动重试 3 次、就绪等待 2 分钟。一次 `verify -pl app -am` 的测试容器创建由约 104 个（redis 88）降到 21 个（redis 6，其中 1 个在 common 模块）。新测试类的写法见 app/CLAUDE.md。遗留：pub/sub 不分库（缓存失效广播会跨上下文送达，只多清一次本地缓存）。
- **用户决定（2026-11-17）**：①问题都在上线前解决：M1–M4 不保留旧实现，M5 只在 staging 那周保留切回开关，旧实现清理（MC）提前到 12/18 冻结前；②M5 支付在 R5 合并后立即开工，与 M1–M4 并行；③第一方触点按退出制、第三方分析先同意（已加入律师清单，确认前生产开关 `analytics.touchpoint` 关闭）；④供应链接入现有链路改为同步调用。总控确认：#11 父单级事件取公共祖先；B2 缺省父优先、新行为由 shopping 配置打开（#103）。细节见 `docs/plans/platform-spi-wave3.md`、`platform-spi-wave5.md` 开头「总控决定」。
- **律师清单新增**：第一方触点与归因按退出制（未点同意横幅的访客也记录站内来源，不给第三方）是否可行（K1，已写入 `docs/legal/review-checklist.md` Privacy Policy 一节，含隐私政策需补的披露）。

- **泳道 A 业务身份**：A1 `shop-spi-base`（PR #43）、A2 业务身份注册表与解析器（platform-config `BizIdentityApi`，表 biz_identity 预置 6 个身份，后台只读列表 `/api/admin/v1/system/biz-identities`，PR #48）已完成；A3 订单写入 `biz_code`（迁移 V202612229010 加列并回填，落单逐子单 `BizIdentityApi.resolve`，六个交易事件末尾加 `bizCode`、保留旧签名构造器，订单查询视图带 bizCode，PR #49）已完成。下一步 A4–A6 下游单据带 `biz_code`：子单级取值用 `OrderPaid` / `OrderClosed` 等子单事件或 `trade_order.biz_code`，不要用父单级 `OrderCreated` / `OrderAddressChanged` 的 bizCode（取公共祖先，platform-spi #11）。遗留：platform-spi #3——契约值对象 Money、Quantity 在 `com.yuanyuan.common` 包，运行时共享白名单不能只放行 `com.yuanyuan.spi.`（R 泳道定）；#5、#10——库存加供应商仓类型（S1）时取值须叫 `SUPPLIER`，且须把仓类型带进 `WarehouseBrief` / 预演结果，交易落单才能从 null 改为 `ShipNodeType.parse(type)`（否则直发单落成 self.vsmall.2c）；#8——业务身份列表暂用 system:config 权限，R6 编辑界面再定专用权限码；#11 父单级事件取公共祖先，总控已确认。A3b 交易侧下游取值接口（`OrderForAftersaleView.bizCode`、只读 `OrderBizCodeQueryApi.bizCodesByOrderNos` 单次最多 500、父单身份 `OrderBizCodeService.parentBizCode`，platform-spi #14，PR #52）已完成；A4–A6 可并行。**请总控确认 platform-spi #15**：payment、fulfillment 被交易依赖，不能调用交易接口做回填，A4 / A5 的回填与 PayPal 预建单取值需改由交易侧传入或推送。 **A4 支付单与退款单 biz_code（platform-spi #16–#21，PR #56）已完成**：支付单取父单身份，由交易在 `pay`（卡 / PayPal / 零元单）与关单 `tryClose`（墓碑行，补充文件未点名的第三个调用点，#18）传入；退款单取原支付单；10 个支付事件带 bizCode（父单级值，A6 结算按子单记账时注意，#20）；存量由交易任务 `trade.payment-biz-code-backfill` 周期推送回填（没有用一次性 + sys_config 标记，#19）；PayPal 预建单不落支付单，无需单独取值（#21，请总控确认）。 **A4 dev 验证（e24e6e3，2026-11-17）**：worker 启动后首轮回填 `payment biz_code backfill: scanned=405 updated=639 skipped=0`（405 支付单 + 234 退款单）；之后只读查询 pay_order、refund_order 的 biz_code 空值数均为 0（pay_order：self.vsmall.2c 361、voucher.self.vsmall.2c 44）。`scripts/demo/e2e/payment_flows.py --fast-label` 54 / 54 通过（日志 `~/.cache/shop-spi/logs/A4-payment-flows.log`）；演示新建的 6 张支付单、4 张退款单全部带 `self.vsmall.2c`，其中 15:24:54 回填轮之后新建的 5 张支付单、4 张退款单是写入时就带的值（写入路径本身已验证，不是回填补的）。 **A5 履约单、发货单、售后单 biz_code（platform-spi #30–#36，PR #54）已完成**：履约取交易建单命令 `FulfillCommand.bizCode`（子单 `trade_order.biz_code`），实物、送装、上门服务、券、凭证都覆盖，改派拆单与补发沿用原发货单；售后单取 `getOrderForAftersale(..).bizCode()`；存量三张表都在迁移 V202612229030 / 9040 里按 seller_id + 履约类型回填（与 A3 同一规则，发货单取所属履约单），不需要交易侧回填任务；履约 9 个、售后 6 个事件带 `bizCode`。**请总控确认 #33 事件范围**（工单、券使用、轨迹异常等事件未加，A7 若要求全部带再补）。dev 核对（部署 d7131be）：fulfillment_order、delivery_order、aftersale_order 三表 biz_code 空值均为 0（履约单 430 张、售后单 286 张）；`reverse_flows.py --fast-label` 46/46，与基线一致（日志 `~/.cache/shop-spi/logs/a5-reverse-11171106.log`）。
- **A7 观测与收尾**（已完成，PR #60、#66，设计变更 platform-spi #60–#67）：38 个事件与 7 个 api record 只保留规范构造器（守护 app `BizCodeConstructorGuardTest`）；日志 MDC 键 `biz_code`（模块事件监听入口按事件、交易发起支付 / 取消 / 关单与履约打单按单据；交易发起支付新增 INFO `pay order: parent=…`）；`shop_orders_created`、`_amount`、`shop_orders_closed`、`shop_payments`、`shop_refunds`、`shop_label_attempts` 加 `biz` 标签（空为 unknown），交易健康看板加 `biz` 变量；结算凭证优先取事件 bizCode（旧事件仍按订单号查）；工作台经营指标可按业务身份筛选（迁移 V202612229070，含子身份；存量汇总只在不筛选时计入）；`BizCodePropagationIntegrationTest` 下单到退款 8 张表一致。**请总控确认 #66**：#33 列出的 35 个事件暂不补 bizCode（消费方都不按身份区分），SPI 规范页“事件统一带 bizCode”保留原文并注明实现现状，若决定补齐约 35 个事件逐个发布点取值。泳道 A（A1–A7）完成。
- **A6 结算凭证与客服工单 biz_code**（已完成，PR #55，设计变更 platform-spi #45–#54）：`ledger_journal`、`cs_case` 加 `biz_code`（V202612229050、V202612229060）；凭证取触发事件的 bizCode，没有时按事件里的订单号查交易 `OrderBizCodeQueryApi`（settlement 新增依赖 trade :: api，不成环）；工单按关联订单取；客服 7 个事件加 `bizCode`；存量由 worker 任务 `settlement.biz-code-backfill`、`cs.biz-code-backfill` 回填（启动 1 分钟后一次、之后每天，只写空串行）。与订单无关的凭证（提现、库存、期初估值）与工单留空。已知限制（#48，总控已接受）：业务号不是订单号的存量凭证（包裹、售后、赔付、退款、拒付号）回填不了，只影响 dev / staging 测试数据。dev 核对结果见合并后的跟进提交。
- **C1 短链站点 go.{base}**（2026-11-16，PR #42，设计变更 platform-spi #110）：网关新增 `go.{base}`，短码改写到后端 `/go/{短码}`（每 IP 限流、不带 Cookie），`/bio` 到买家站，其余 404；本机临时网关检查全部通过。后端短链接口在 K1，之前访问短码得到应用的 404。dev 未开域名方式，dev 上只有旧端口 `/go/` 可验。
- **K1 触点、短链、订单归因**（2026-11-17，PR #62，设计变更 platform-spi #400–#414）：新模块 `modules/analytics`。买家站 proxy 在落地页面服务端调用 `POST /api/buyer/v1/analytics/touchpoints`（UTM、外站来源、新访客；300 毫秒超时），后端回答可追踪时下发第一方 Cookie `yy_aid`（HttpOnly、30 天）；下单时随子单保存（`ext_attrs["plat.anon_id"]`），登录时合并到用户；OrderPaid 后按 30 天窗口算三种模型写 `ana_order_attribution`。短链 `GET /go/{code}`（C1 网关已转发）302 到本站页面并按小时计点击（机器人另计），后台 `/api/admin/v1/analytics/short-links`（权限 `analytics:link`，菜单在 K3）。同意按退出制（拒绝分析、撤回、GPC 不记）。三个开关默认关：`analytics.touchpoint`（律师确认前生产不开）、`analytics.attribution`、`analytics.shortlink`；dev / staging 打开验证。
  - **dev 核对（2026-11-17，dev `737d199`，三个开关已在 dev 打开）**：①带 `utm_source=pinterest` 等 UTM 经网关访问首页 → 买家站下发 `yy_aid`（HttpOnly、30 天，响应 `private, no-store`）→ 同一浏览器登录、加购、PayPal（模拟）下单支付 → 子单 `ext_attrs.plat.anon_id` 与 Cookie 一致，`ana_order_attribution` 三行（FIRST / LAST_NON_DIRECT / LINEAR），来源 pinterest / social / k1_dev_check / pv_k1dev，权重 1、金额 30.00（商品 $30，不含运费与税），biz_code self.vsmall.2c 与订单一致；②后台建短链 → `GET localhost:8000/go/<码>` 302 到本站并带 UTM 与 `utm_id=sl_<码>`，无 Set-Cookie，`clicks = 1`；③首页、搜索、帮助、结算页渲染 200，buyer-web 日志无错误；④真实后端 Playwright（desktop，经网关，含结算、售后、商品、服务券用例）56 通过、37 跳过、1 失败（a11y 法律页 networkidle 超时，单独重跑 4/4 通过，判定偶发）；另一次运行中 smoke「类目页可被 CDN 缓存」失败，原因是新访客在类目页拿到 yy_aid，跟进 PR #65 修复（platform-spi #415）。`scripts/demo/e2e/gap_flows.py` 未跑（OTP 每 IP 每小时 20 次，留给下一次全量演示）。
- **K4 Google Merchant Center 商品 feed**（2026-11-18，PR #89，设计变更 platform-spi #440–#447）：feed 放 search 模块、复用 sitemap 链路（K4-1）。`merchant_feed_item` 按 offer 由商品、价格、库存事件增量维护，worker `search.merchant-feed-generate` 每小时生成 `feeds/google-merchant.xml`（RSS 2.0 + `g:`），买家站公开 `/feeds/google-merchant.xml`；下架 / 停售 / 缺货标 out_of_stock，下架超过 30 天移除；链接带 `utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings`；无 GTIN 且无「品牌 + 型号」按 `identifier_exists = no` 申报，品牌缺省为店铺品牌 `vsmall`。开关 `search.merchant-feed` 默认关闭（dev 已打开验证）。
  - **需要你处理（上线后）**：①在 Merchant Center 登记 feed 地址 `https://www.{基础域名}/feeds/google-merchant.xml`（产品 → 数据源 → 添加商品来源 → 定期抓取，每天），并在生产打开开关 `search.merchant-feed`；②在 Merchant Center 账号级配置运费与退货政策（feed 不带 `g:shipping`）；③网站验证与声明 `vsmall.cc`。账号到位后按 wave3 K4 卡复演诊断页错误与警告数并记在这里；复演前只记「本地校验通过」。
  - **dev 核对（`26dfa7f`，2026-11-18）**：dev 已打开 `search.merchant-feed`，手动执行 `search.merchant-feed-generate` 成功（耗时 2.3 秒，worker 日志 `merchant feed written: items=29`）；`merchant_feed_item` 有 29 条 in_stock、2 条 not_physical（服务券与凭证被排除）。`curl http://localhost:8000/feeds/google-merchant.xml` 返回 200 `application/xml`（20 KB、RSS 2.0、29 条），`/feeds/other.xml` 返回 404。逐条检查：价格均为 `NN.NN USD`、可售状态取值合法、链接都带 `utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings`；dev 商品都有品牌 VS Mall 和型号，所以全部按「品牌 + mpn」申报（没有无标识条目）；图片 200。dev 的链接与图片是 http（dev 的 `BUYER_BASE_URL` 和 MinIO 都是 http），生产应为 https。
  - **dev 发现缺陷（已修，PR #95，见 platform-spi #448；断言改动用户 2026-11-18 批准）**：商品路由的 `v` 是**产品 id（规格）**，不是 offer id；feed 链接 `?v={offerId}` 被 301 到款页并丢掉 `v`，买家落到默认规格，价格可能与 feed 不一致。卡写的就是 `?v={offerId}`，实现照卡做了，单测与集成测试也按 offer id 断言。修复：链接改为 `?v={productId}`，同时改 K4 自己测试里的这两处断言（K4 刚合并的测试，含义变化，不是等价改写）。
- **K3 支付后问卷与流量分析报表**（2026-11-18，PR #90，设计变更 platform-spi #420–#428）：支付成功页可跳过的“How did you hear about us?”（一个父单只问一次，答案写到每个子单，`ana_order_survey`；他人订单 403，已答 409）；日汇总 `ana_daily_channel_stats`（业务日 × 三种模型 × 来源，worker `analytics.daily-channel-stats` 每小时第 30 分重算前一日与当天）；毛利只对已发货子单（按包裹号读账本 COGS 凭证，未发货为空，#424）；管理后台「营销与导购 → 流量分析 / 短链」（`analytics:read` 新增、`analytics:link`，自营运营预置授权）。漏斗待 K2，页面显示“未接入”。开关 `analytics.survey` 默认关，dev 已打开（见上线前配置）。
  - **dev 核对（`26a2a6e`，2026-11-19）**：dev 已打开 `analytics.survey`，K1 三个开关仍为 1。脚本 `~/.cache/shop-spi/tmp/K3/devcheck.py`（日志 `~/.cache/shop-spi/logs/k3-devcheck-26a2a6e-run3.log`）7 / 7 通过：带 `utm_source=pinterest&utm_campaign=k3_dev` 访问首页 → 新买家 PayPal（模拟）下单支付 → 归因三行 pinterest；Playwright 在支付成功页看到问卷、选 Pinterest 提交后显示致谢，刷新不再出现，浏览器控制台无错误；`ana_order_survey` 一行 PINTEREST，再提交 409 `ANA_SURVEY_ANSWERED`；后台手动执行 `analytics.daily-channel-stats` 后渠道表 pinterest / k3_dev 的订单数与销售额与归因表直接查询一致（3 单 $90.00），自报来源 PINTEREST 与自动归因 pinterest 并排；后台「流量分析」（活动层级、折线、漏斗“未接入”）与「短链」页渲染正常。buyer-web 日志无错误。买家站 Playwright 对 dev：smoke 8 通过（checkout 用例无后端时跳过 1），带真实后端的 `checkout.spec` + `trade.spec` 5 / 5 通过。毛利列未在 dev 验证（这几单未发货，按设计显示“-”）；前两次核对脚本因脚本自身问题（导出的 XSRF Cookie 设成 HttpOnly）答题失败，顺带用 API 给两单记了 FRIEND，属测试数据。
  - **dev 部署问题（已处理，PR #97：migrate 缺省上限 1536m、prod.env 同步，并限制 malloc 分区与元空间）**：合并后 runner 的 deploy-dev 两次失败，`migrate` 容器被 cgroup OOM 杀掉（exit 137，`MIGRATE_MEM_LIMIT` 缺省 1024m，anon-rss 约 1.04GB），web / worker / buyer-web 停在 Created、dev 停服约 1.5 小时；迁移 9316–9318 已成功执行。已在 runner 检出目录用 `MIGRATE_MEM_LIMIT=1536m bash scripts/deploy-dev-local.sh` 手动部署恢复（dev.releases `26a2a6e`）。之后的合并部署大概率同样失败，需要改 `compose.yaml` 的 migrate（缺省上限调到 1536m，或像 web 一样加 `MALLOC_ARENA_MAX=2`、`MaxMetaspaceSize` 上限）。
- **K2 漏斗事件（PostHog 接入包）**（2026-11-19，PR #100，设计变更 platform-spi #429–#439）：新契约 `spi/shop-spi-analytics`（`AnalyticsSinkProvider`：批量采集 + 漏斗查询端口）、TCK `AnalyticsSinkProviderTck`、接入包 `plugins/shop-plugin-analytics-posthog`（包 `analytics-posthog`、提供方 `posthog`、非关键，JDK HttpClient，不引 PostHog SDK）。加购之后的服务端事件（cart_item_added、checkout_started、shipping_info_added、order_submitted、order_paid、order_shipped / delivered、checkout_error、payment_failed、search_no_result）先写 analytics 的发件箱 `ana_event_outbox`，worker `analytics.event-forward` 每分钟转发（只发已同意分析的访客与用户；PostHog 不可用时退避重试，下单不受影响）；买家站在同意后直接发 session_started、product_viewed、out_of_stock_viewed（distinct_id = yy_aid，登录时 `$identify`）。后台「流量分析」漏斗卡片接上（8 步，缓存 1 小时）。本地模拟服务 `posthog-mock`（dev 12115、staging 22115），runbook `docs/runbook/posthog.md`，事件字典 `docs/analytics/events.md`。三个开关默认关：`analytics.posthog`、`analytics.posthog.browser`、`analytics.posthog.replay`（预留）。
  - **对桩通过，待账号到位后复演**（runbook「复演」）。**需要你处理**：①开 PostHog 项目（美国区）并设费用上限，给出项目 key、只读个人 key、项目 id（写进 secrets 文件，见 runbook）；②律师确认隐私政策披露 PostHog 后，生产再打开 `analytics.posthog`、`analytics.posthog.browser`。
  - **dev 核对（`c8b6b61`，2026-11-20，总控执行，日志 `~/.cache/shop-spi/logs/k2-devcheck-c8b6b61.log`）**：dev 上 `analytics.posthog` 原为关闭，核对时临时打开（结束已恢复关闭），清空 posthog-mock 后用 `supply_cj.py` 走一单（下单、支付、发货，22 项通过）。演示买家没有分析同意，`ana_event_outbox` 的 7 条（cart_item_added、checkout_started、shipping_info_added、order_submitted、payment_failed、order_paid、order_shipped）全部 DROPPED（`no analytics consent`），posthog-mock 收到 0 条——「未同意不发第三方」在 dev 成立。**未在 dev 验证**：已同意买家的事件送达 PostHog 与载荷不含个人信息（演示脚本没有「同意」一步；由 `AnalyticsFunnelIntegrationTest` 覆盖），待给演示脚本加 `POST /api/buyer/v1/privacy/consents` 后补测，或 PostHog 账号到位后随复演一起做。
  - **dev 补测：已同意买家全链路（`42529c1`，2026-11-21，K2 执行，日志 `~/.cache/shop-spi/logs/k2-devcheck-42529c1.log`，脚本 `~/.cache/shop-spi/tmp/K2/devcheck.py`）9 / 9 通过**：临时打开 `analytics.posthog`、`analytics.posthog.browser`（结束已恢复关闭）→ Playwright 带 UTM（pinterest / k2_dev）落地、同意层「Accept all」、搜索并打开测试商品，浏览器直接向 posthog-mock 发出 session_started、product_viewed（distinct_id = yy_aid）→ 同一 yy_aid 登录（`$identify` 关联到 `u_<id>`）、加购、结算（默认地址）、PayPal（模拟）支付 → 手动执行 `analytics.event-forward` 后 posthog-mock 收到 cart_item_added、checkout_started、shipping_info_added（state CO、运费、税）、order_submitted（payment_method paypal）、order_paid（attributed_source pinterest，与归因表一致）；所有事件 JSON 不含买家邮箱、姓名、电话、街道、邮编；本买家发件箱 6 行全部 SENT。后台漏斗接口 connected = true，session_started → order_paid 七步各 1、order_shipped 0；Playwright 打开后台「流量分析」漏斗卡片 8 行、无「未接入」。buyer-web 日志无错误；买家站 Playwright 对 dev（smoke、product、checkout、trade，desktop）11 通过、9 跳过（需真实后端变量的用例）、0 失败。
  - **dev 核对中发现并修复**（PR #143，platform-spi #460）：首个页面还没有 yy_aid 时浏览端 session_started 被标为已发却没发出、空 id 被缓存，有序漏斗整体为 0。**请总控决定（K1 现象）**：dev 上同一浏览器首访的几个并发页面请求可能各得到不同的 yy_aid（触点记在先下发的 id 上、Cookie 最终是另一个，第 3、4 次核对的 UTM 订单因此归为 direct）；另外同意层回写后端是尽力而为，第 4 次核对中「Accept all」后访客的分析同意没有落库（浏览器控制台有 403，疑似首个页面 XSRF Cookie 未就绪）（K2 先同意制下该访客的服务端事件就会被放弃）；核对脚本为此显式回写了一次同意。
- **X1 热度来源与 selection 骨架**（2026-11-19，PR #106，设计变更 platform-spi #600–#615）：新契约 `spi/shop-spi-trend` 与 TCK（行为用例 `TrendSourceBehaviorTck` 也给平台默认提供方用）；接入包 `plugins/shop-plugin-trend-youtube`（包 `trend-youtube`、提供方 `youtube`、非关键，只做验证与周序列）与本地模拟服务 `deploy/docker/trend-mock`（12117）；新模块 `modules/selection`：站内、人工导入、网页搜索三个平台默认提供方，每日任务 `selection.signal-collect`（洛杉矶 03:10，一个来源失败其余照常），后台「智能选品 → 热度来源」与人工导入。X1-1：`shop-spi-ai` 升 1.1（服务端网页搜索，Claude 包、claude-mock 同步；`AiModelTest` 版本断言改 1.1 经用户 2026-11-19 批准），搜索按次计费 `agent.ai.price.web-search`。analytics 只读追加 `ProductTrafficApi`（`ana_order_offer`），search 只读追加 `SearchQueryStatsApi`。开关 `selection.enabled`、`selection.source.websearch` 默认 0。
  - **dev 核对（`b83a278`，2026-11-19）**：web / worker 启动日志 `SPI package trend-youtube 0.1.0-SNAPSHOT active, providers [YoutubeTrendSource:youtube]`；trend-mock、claude-mock（重建，带 web_search 模拟）healthy。脚本 `~/.cache/shop-spi/tmp/X1/devcheck.py`（日志 `devcheck-b83a278.log`）：dev 已打开 `selection.enabled`、`selection.source.websearch`、**`agent.ai`（原为 0；打开后 dev 上其他 AI 调用也打到 claude-mock）**；经后台 `PUT /api/admin/v1/selection/sources/{code}`（带合规确认）启用 youtube、websearch；经后台手动执行 `selection.signal-collect` → `sel_collect_run` 当天 internal DISCOVER 成功 10 条、websearch DISCOVER 成功 12 条、youtube VERIFY 成功 20 条（对当天前 10 个主题各 COUNT + VIEWS）；`sel_signal` internal 10（SEARCH_QUERY 8、自报来源 KEYWORD 2）、websearch 12、youtube 20；`agt_ai_call` 4 行 `trend.discover` OK（claude-haiku-5-5，每次约 0.0102 美元，含 1 次搜索 0.01）；claude-mock 收到 4 个带 web_search 的请求，trend-mock 收到 20 个 search / videos 请求。Playwright 打开「智能选品 → 热度来源」：四个来源、采集记录、最近信号与导入区都渲染，无页面错误（截图 `~/.cache/shop-spi/tmp/X1/trend-sources.png`）。注意：后台改开关后 worker 的开关缓存 30 秒，紧接着手动执行会记「selection.enabled is off」直接结束，等半分钟再执行。
  - **对模拟服务通过，待账号到位后复演**：YouTube Data API 项目 key（Google Cloud 建项目、开 YouTube Data API v3、建 API key，写进 secrets 文件 `SHOP_SECRET_<环境>_YOUTUBE_API_KEY` 并设 `YOUTUBE_BASE_URL` 为官方地址）到位后 dev 跑一次采集核对配额与数据；Claude key 到位后网页搜索来源跑一次（Haiku 5.5 基础版网页搜索不可用时把 `selection.websearch.model-tier` 改 STANDARD）。
  - **上线前配置**：生产打开 `selection.enabled` 前在后台确认各来源的合规等级再启用；网页搜索另开 `selection.source.websearch`（每检索式最多 3 次搜索，约 10 美元 / 千次）；选品 AI 子预算 `agent.ai.role-budget.selector` = 120。
  - **给 X2 的提示**：X2-3（STANDARD 改 Sonnet 5.5）未做，改 `agent.ai.model.standard` 缺省会动 `AiModelGatewayIntegrationTest` 两处断言，须先报告；`sel_signal.strength` 留空待归一；YouTube 的 `verify` 已在每日采集里对前 10 个主题跑（约 1,010 单位 / 天），X2 打分再验证要算进配额。
- **X4 上架后复盘、AI 采纳率与命中率**（2026-11-20，PR #127，设计变更 platform-spi #660–#673）：智能选品上架的商品在第 7、14、30 天（之后每 30 天）自动生成复盘卡片（任务 `selection.review-cards`，洛杉矶 06:15），实际对比上架时报告的预期（30 天销量区间按窗口折算）；指标只经各模块新增的只读 api（交易 `ProductSalesQueryApi`、售后 `AftersaleStatsApi`、供应链 `SourceHealthApi`、流量分析 `ProductTrafficApi` 追加两个查询）。AI 给加推 / 维持 / 调整 / 观察 / 建议下架之一，代码护栏把关（下架须满足条件之一，否则改为观察）；运营采纳后执行：加推生成帖子草稿、调整提交商品修改建议（走审核）、建议下架执行下架。采纳率与命中率按月汇总（任务 `selection.hit-rate`，06:45），后台「上架复盘」「AI 采纳率与命中率」两页。综合分供应维补供应商历史缺货率与纠纷率，公式版本 v2。开关 `selection.review` 默认 0。
  - **与卡不同**：①动作网关（N2）未合并，采纳即执行（护栏在 `ReviewActionExecutor`），`ListingDelistAction` / `ListingRetitleAction`、`agt_action_policy` 与网关测试待 N2（#668）；②改标题主图走商品修改建议（不直接写，受「审核须另一人」开关约束），主图由人从商品现有图片里选，AI 只给标题与提示（#666）；③按商品的曝光、详情页访问、加购拿不到（漏斗只到全站），卡片注明，流量参考用短链点击（#665）；④两页暂未进左侧菜单（`menu.test.tsx` 对选品子菜单做了精确断言，改它须先报告），由「今日推荐」页头进入（#672）；⑤卡步骤 5「帖子互动回流」等 G4 的 `PostPerformanceApi`，未做（#673）。
  - **请用户确认**：#660 供应维 v2 的权重（库存 0.35、时效 0.35、历史可靠性 0.30；缺货率 20%、纠纷率 10% 记满扣）与样本下限（近 90 天 10 张采购单）；#663 复盘下架阈值（退货率 15%、纠纷率 5%、至少 5 单才按比率判、连续缺货 14 天），以及「长期缺货的商品即使没流量也可建议下架」；#664 命中率口径（观察、驳回的商品不计；采纳下架后的不评估）。
  - **请总控确认**：#672 是否把两页加进「智能选品」菜单（要改 `menu.test.tsx` 第 49 行的 `toEqual` 断言：在 `/selection/today`、`/selection/sources` 后追加 `/selection/reviews`、`/selection/ai-stats`）。
  - **上线前配置**：打开 `selection.review` 前确认 `growth.enabled`（加推要生成草稿，关闭时采纳会失败、卡片保持未处理）与 `agent.content-guard`（改标题过内容红线）；`selection.review.boost-platforms` 改成实际要发的平台。
  - **dev 核对（`c8b6b61`，2026-11-20，总控执行，脚本 `~/.cache/shop-spi/tmp/X4/devcheck.py`、日志 `devcheck-c8b6b61.log`、截图 `admin-reviews.png` 等）**：迁移 9375–9377 已执行；dev 没有经一键上架真正上架的商品，用测试数据把一个在售 offer 挂成选品上架实例（上架时间回拨 8 天）。手动执行 `selection.review-cards` 生成 D7 卡片：对比预期 BELOW，AI 建议 BOOST，护栏按数据不足改为 WATCH（`INSUFFICIENT_DATA`）；指标来自 trade / supply / analytics 只读 api（销量 0、缺货 0 天、短链点击 0）；不采纳记为 DECLINED / RECORDED；`selection.hit-rate` 后 ai-stats 有 2026-11 的 LISTING 与 REVIEW 统计；Playwright 打开「上架复盘」（1 行、抽屉含「对比预期」）与「AI 采纳率与命中率」，页面错误 0。注意：开关变更后 worker 约 30 秒才读到新值，第一次手动执行在开关生效前跑完、没有生成卡片，重跑后正常。核对后 `selection.review` 恢复为关闭、测试数据已删（`sel_ai_stats` 的汇总行下次 hit-rate 任务会重算）。
- **X3 今日推荐与一键上架**（2026-11-19，PR #116，设计变更 platform-spi #640–#655）：后台「智能选品 → 今日推荐」（推荐列表 + 上架进度）与候选详情（可编辑的上架预览、AI 上架文案、改价实时重算毛利、通过并上架 / 观察 / 驳回）。「通过并上架」是可续传的七步流程（入库 → 素材 → 发品协议 → 审核 → 绑定 → 设价 → 上架），只经各模块 api，失败从断点续；调用方类型新增 SELECTION（X3-1）；「审核须另一人」开关同样作用于发品协议（X3-2，现有测试断言未改）。开关 `selection.listing` 默认 0。
  - **与卡不同**：动作网关（N2，PR #92）未合并，「通过并上架」为人工确认即执行，护栏在 `ListingGuards`；N2 合并后补 `ListingPublishAction`、`agt_action_policy` 与网关测试（#644）。决定状态放 `sel_decision`（#641）；不传 listingTaskId（#646）。
  - **请用户确认**：#647 一键上架的合规申报——类目要求申报时由运营确认「无需 Prop 65 警示、非危险品、不含电池」，带电或危险品走供应链后台的发品草稿。
  - **上线前配置**：打开 `selection.listing` 前打开 `agent.assets`、`agent.content-guard`（否则图片按供应商缺省授权直接用、红线只查违禁词与功效）与 `product.review.require-different-reviewer`；确认 `selection.listing.per-day`（3）、`.max-stock-cap`（50）。
  - **dev 核对（`a722378`，2026-11-20，脚本 `~/.cache/shop-spi/tmp/X3/devcheck.py` + `pw-x3.mjs`，日志 `devcheck-a722378.log`，截图 `admin-today.png`、`admin-detail.png`、`admin-listing.png`）**：迁移 9363–9365 已执行。复用 S5 dev 核对登记的 CJ 供应商（cj-mock，连接 `cj-main`）；人工导入线索「ceramic mug」后重跑当天流水线（临时关 `agent.ai` 走规则聚类——claude-mock 聚类只回样例主题「mock」，跑完已恢复；删了当天 `sel_pipeline_run`、`sel_score`，同 X2），得到候选 CJP-MUG-002（PASSED，建议价 16.99，毛利 32.4%）。Playwright：「智能选品 → 今日推荐」列出该候选 → 详情（信号证据、同主题货源、成本拆解、各维分数、「AI 报告未生成」、改价试算达到底线）→ 生成 AI 文案（claude-mock 回 mock 文案）→ 补卖点与描述、填类目 → 通过并上架。流程：①货源入库（经 cj-mock 目录 `importFromCatalog`）、②素材登记 已完成；③发品提交按预期失败并在页面显示原因：`IMAGE_FETCH_FAILED images[0].url`（cj-mock 的图片是 `cf.cjdropshipping.example` 假域名，发品协议转存抓不到）与所选 dev 类目的必填属性 `capacity_cups`。**③之后（审核、绑定、设价、上架、买家站搜到）在 dev 走不通，待 cj-mock 提供可抓取的图片（或 CJ 沙箱账号）后复演**；这几步由 `SelectionListingIntegrationTest` 对真实模块覆盖（本机图片服务）。dev 已打开 `selection.listing`、`supply.sync`（演示用）。页面问题：预览里改价试算的成本表在窄列里竖排显示（不影响功能，后续调宽）。
- **X2 选品流水线与综合分**（2026-11-19，PR #111，设计变更 platform-spi #616–#634）：selection 新增每天的流水线（任务 `selection.pipeline`，洛杉矶 04:30 起每小时、按业务日断点续跑）：信号归一（同来源 30 天分位数）→ Haiku 批量聚类成趋势主题（AI 不可用时按关键词规则兜底）→ 经 `SourceCatalogApi.search` 匹配货源、Haiku 重排留 3 个 → 代码算到手成本、建议价与毛利（`LandedCost`，每个成本项有单测）→ 五条硬过滤 + feed 必填项 → 六维打分 × 置信系数（`score_version` = 权重哈希）→ 前 30 名 Sonnet + 网页搜索的分析报告（7 天复用；只认带引用的竞品价格重算竞争维）。supply 只读追加 `SourceQuoteApi`（货源详情、库存、运费试算，X2-1）。查询 `SelectionQueryApi`（后台页面在 X3）。总控决定 X2-3：AI 标准档缺省改 Sonnet 5.5（只改仍是旧缺省 Opus 的环境，补 Sonnet 单价）；用户批准的 `AiModelGatewayIntegrationTest` 断言改动没用上——该类改为在 `@BeforeAll` 固定 Opus，断言一处未改（原因见 #632）。开关 `selection.pipeline`、`selection.ai-report` 默认 0。
  - **dev 核对（`c9a7a23`，2026-11-19）**：脚本 `~/.cache/shop-spi/tmp/X2/devcheck.py`（日志 `devcheck-c9a7a23.log`）。dev 已打开 `selection.pipeline`、`selection.ai-report`（`selection.enabled`、`agent.ai` 是 X1 核对时打开的）；`agent.ai.model.standard` 已是 `claude-sonnet-5-5`（迁移 9349 生效）。当天 42 条信号（internal 10、websearch 12、youtube 20）。后台手动执行 `selection.pipeline` 后一次跑完：运行 DONE / SUCCEEDED，归一 40 条（自报来源 2 条不参与），**聚类 RULE**、主题 11 个，候选 0、推荐 0、报告 0，`score_version = sv-cd902d5039ff`。
    - 聚类没走 AI：批量提交与同步调用都被网关个人信息守卫拦下（`PII_BLOCKED`、`PII:CARD`）——类目清单里的 19 位雪花类目 id 被当成卡号，按设计降级为规则聚类、流水线没中断。已修：发给 AI 的类目清单改用序号（platform-spi #634，跟进 PR #113）。
    - 候选为 0 是预期：dev 只有一个人工供应商（`manual`，没有目录端口），11 个主题都标 NO_MATCH。CJ 接入包（S5，PR #109）合并后 dev 复核货源匹配、测算、打分与报告。
    - 修复后复核（`b4e790e`，日志 `devcheck-b4e790e.log`；先删了 dev 当天的 `sel_pipeline_run`、`sel_score` 再跑）：聚类走批量（`cluster_mode = BATCH`），批次 ENDED 后 `AiBatchCompleted` 接着跑完（WAITING_BATCH 约 10 分钟，即 `agent.ai-batch-poll` 的轮询间隔），`agt_ai_call` 一条 `selection.cluster` OK（claude-haiku-5-5，0.000354 美元）。claude-mock 只回一个样例主题「mock」，AI 给的类目序号 1 已换回真实叶子类目 id（2116871757699833858），说明序号映射在 dev 生效。主题都标 NO_MATCH（没有带目录端口的供应商），候选、分数、报告仍为 0，等 S5 合并后复核。
  - **请用户确认**：#620 建议价上限（「(货源价 + 运费) × 4」与信号里观察到的同类售价中位数取小；不加上限时「毛利不足」这条过滤永远不会命中）；#622 六维的具体公式（卡与选品页只给了权重）；X2-4 一期重点品类（`selection.focus-category-ids`，空 = 不限）。
  - **上线前配置**：生产打开 `selection.pipeline` 前确认供应商（`selection.supplier-ids` 或全部启用中的）有目录端口（CJ，S5）；打开 `selection.ai-report` 前确认 Claude key 与选品子预算 120 美元 / 月（前 30 名每天一份报告，Sonnet + 最多 5 次搜索，约 0.05–0.1 美元 / 份，7 天内复用）。
  - **给 X3、X4 的提示**：①X3 驳回主题写 `sel_topic.status = 'SUPPRESSED'`、`suppressed_until = 今天 + selection.suppress-days`（`PipelineRepository.suppressTopic`），流水线到期自动恢复；②候选只有外部 id（`supplier_id`、`ext_product_id`、`ext_variant_id`），一键上架第一步用 `SourceCatalogApi.importFromCatalog` 登记货源；③运营改价时按 `LandedCost.at(货源价, 运费, 新价, PipelineSettings.costParams())` 实时重算毛利（成本快照在 `sel_candidate`）；④列表与详情的文案都是资源 key（`SELECTION_REPORT_STATUS.*`、`SELECTION_FILTER.*`、`SELECTION_NOTE.*`、`SELECTION_BASIS.*` + 参数），页面按语言渲染；⑤X4 复盘的「预期」取报告 `expectation`（`sel_ai_run.output`）；供应维的历史缺货率、纠纷率由 X4 积累后补进 `ScoreModel.supply`（公式版本升 v2，`score_version` 随之变化）；⑥合规规则集目前没有品牌 / IP 词类（G1 只加了 CONTENT_REDLINE），以后加了在 `CandidateScorer.brandWords` 追加。
- **N1 AI 模型接入**（2026-11-18，PR #84，设计变更 platform-spi #500–#512）：契约 `spi/shop-spi-ai`（`AiModelProvider`：补全 + 可选批量端口）、AI TCK `com.yuanyuan.spi.tck.ai.AiModelProviderTck`、接入包 `plugins/shop-plugin-ai-claude`（包 `ai-claude`、提供方 `claude`、非关键；官方 Java SDK 3.3.0 与 27 个传递坐标只在包的 `lib/`，平台依赖树无 `com.anthropic`）。新模块 `modules/agent`（N2、N3 继续在此）：`AiCompletionApi` → `AiModelGateway`（开关 `agent.ai` 默认关 → 提示词版本与哈希 → 个人信息守卫（姓名、邮箱、电话、地址、卡号，命中拒绝 `AGT_PII_IN_PROMPT`）→ 月预算预检（`AGT_AI_BUDGET_EXHAUSTED`「AI 本月额度已用完」）→ 事务外经运行时调用 → 按实际模型计价、累加预算、审计 `agt_ai_call` 只存哈希不存原文）；批量 + worker 任务 `agent.ai-batch-poll` + 事件 `AiBatchCompleted`；审计保留 13 个月（`agent.ai-call-purge`）。本地桩 `deploy/docker/claude-mock`（compose，dev 12114、staging 22114），runbook `docs/runbook/claude-api.md`。
  - **对桩通过，待 key 与预算到位后复演**（runbook「复演」：dev 真实 key、预算 5 美元，结构化输出与批量各一次，核对审计费用与 Console 用量）。
  - **请总控确认**：#506 ①运行时给包的 `CallBudget` 仍是 unlimited（接上要改 shop-spi-runtime，卡范围外），预算只在网关执行；统一计量（N1-2）单开卡时在运行时加可选工厂。
  - **dev 核对（`df80f90`，2026-11-18）**：web / worker 启动日志 `SPI package ai-claude 0.1.0-SNAPSHOT active, providers [ClaudeAiModelProvider:claude]`；镜像 `/app/plugins/ai-claude-0.1.0-SNAPSHOT/lib/` 28 个 jar，`/app` 其余位置没有 anthropic jar；迁移 V202612229310、9311 已执行，`feature_flag.agent.ai` = 0，`agt_ai_call` 0 行；`claude-mock` 容器 healthy（`/_mock/health` ok）。
- **N2 动作网关与收件箱**（2026-11-18 起，2026-11-20 变基合并，PR #92，设计变更 platform-spi #520–#535，迁移 V202612229387–9389）：`modules/agent` 加动作契约 `AgentAction`（校验、试运行、幂等执行、回滚句柄）、策略表 `agt_action_policy`（动作 × 业务身份，沿身份树**整条**继承，未配置为 L0）、动作网关 `ActionGatewayApi`（开关 `agent.gateway` → 幂等 → 校验 → 试运行 → 级别；总开关 `agent.suggest-only` 一律只建议；读过外部文本不高于 L1；L2 / L3 限额内执行，超限额、影子模式、执行失败降为 L1 进收件箱）、收件箱 `InboxApi`（批准、修改后批准、驳回选原因、批量、撤销：自动的与人批准的都能撤销，对象之后被改过拒绝）、事件 `ActionExecuted` / `ActionRolledBack` / `InboxItemCreated`。示例动作 `product.title.update` 经 `CatalogAdminApi.saveProduct`（等同运营在编辑页只改标题）。后台：顶层「待我处理」（agent:inbox，授给自营运营）、「平台配置 → 自动化级别」（agent:policy，只有管理员；含总开关与手动提交）。
  - **上线前配置**：开关 `agent.gateway` 与 `agent.suggest-only` 默认关闭；第一批 AI 写动作（AI1）上线时再打开 `agent.gateway`。预置策略：改商品标题在 `self.vsmall.2c` 上 L1、`perDay = 20`（起步值，请用户确认）、`perProductPerWeek = 1`。
  - **dev 走查（`3e953f6`，2026-11-21，总控执行，脚本 `~/.cache/shop-spi/tmp/N2/n2_devcheck.py`、日志 `devcheck-3e953f6.log`、截图 `admin-inbox.png`、`admin-automation.png`）**：6 / 6 通过。迁移 9387–9389 已执行，自营运营有 `agent:inbox`；临时打开 `agent.gateway`（结束已恢复关闭），后台提交 `product.title.update` → L1 进收件箱 PENDING、标题未变 → 批准后标题生效 → 撤销后恢复原标题，`operation_log` 有 `agent:*` 审计；Playwright 打开「待我处理」（全部页签有该条）与「自动化级别」（业务身份树显示），页面错误 0。注意：两页标题不是 heading 元素，走查脚本按文字定位。
  - **给接入任务（G2 #714、X3 #644、X4 #668、G3 post.publish、AI1）**：约定写在 `modules/agent/CLAUDE.md`「接入动作网关」——W4-2（selection、growth 在本模块 `application/actions/` 实现 `AgentAction`，agent 按接口收集）、起始级别迁移 `V…__agent__<动作>_policy.sql`（策略 id 预留 2 listing.publish、3 listing.delist、4 listing.retitle、5 post.publish）、开关关闭时不得绕过网关。
- **G1 素材库与内容红线检查**（2026-11-19，PR #104，设计变更 platform-spi #700–#709）：agent 公共素材库 `AssetApi`（`agt_asset` 记来源与授权范围 SITE / SOCIAL_ORGANIC / SOCIAL_PAID / FEED，`agt_asset_usage` 记引用）与内容红线检查器 `ContentGuardApi`（复用商品合规规则库：违禁词、功效宣称，新增类别 CONTENT_REDLINE 存产地、认证、虚假紧迫感、伪造评价、冒充品牌；规则库没有这一类时用内置兜底）。供应链登记货源带图时发 `SourceProductImported`，agent 登记图片，**供应商图片缺省只许站内商品页**（律师待办 G1-2）。后台「营销与导购 → 素材库」（权限 `agent:asset`，自营运营预置）：内容检查、素材列表、改授权（二次确认、写审计）。开关 `agent.assets`、`agent.content-guard` 默认关；发品与巡检结果不变。
  - **需要你处理**：①律师确认供应商商品图（CJ 等）能否用于社媒；确认前保持缺省只许站内，某家供应商协议写明可用后，在 sys_config 加 `agent.asset.supplier-license.<供应商 id>` = `["SITE","SOCIAL_ORGANIC"]`（或在素材库逐张改）。②上线前打开 `agent.assets`、`agent.content-guard`（G2 帖子上线前必须打开）。
  - ~~请总控决定：#707 外部图片转存未做~~ 总控决定单开 G1b，已完成（见下一条）。
  - **dev 核对（`9f23de2`，2026-11-19，脚本 `~/.cache/shop-spi/tmp/G1/devcheck.py`、日志 `devcheck.log`、截图 `admin-assets.png`）**：迁移 9344–9347 已执行；合规规则库在 dev 已有的第 27 版之上发布第 28 版（14 条规则，其中 CONTENT_REDLINE 9 条）。开关关时检查 “Our FDA approved lamp, Made in USA. Today only! I bought this and love it.” 只报 HEALTH_CLAIM（与发品一致）；dev 已打开 `agent.content-guard`、`agent.assets` 后同一段报 CERT_CLAIM（FDA approved）、ORIGIN_CLAIM（Made in USA）、FAKE_URGENCY（Today only）、FAKE_REVIEW（I bought this），每条带位置与说明，正常文案通过；Playwright 打开「营销与导购 → 素材库」，在检查卡片里看到 3 处命中与中文原因。**素材库在 dev 为 0 行**：dev 只有人工供应商（无目录端口），后台登记接口不带图片，货源图片进素材库这条链路只由 app `AssetLibraryIntegrationTest` 覆盖；S5（CJ 目录导入）合并后在 dev 用 cj-mock「加入候选」复核素材库条目（来源 SUPPLIER:<id>、只许站内）。
- **G1b 素材库外部图片转存**（2026-11-19，PR #118，设计变更 platform-spi #730–#736）：product api 新增 `ImageIngestApi`（复用 `SafeImageFetcher`：SSRF / DNS rebinding、15 MB、类型与像素限制不放松；key `assets/<sha256>.<ext>`）；`ObjectStorage` 公开前缀加 `assets/`（桶策略与 static 域网关同步）；agent 登记外部地址图片时入队 `agt_asset_rehost`（V202612229358，回填 G1 时期已登记的图片），worker 任务 `agent.asset-rehost`（每分钟、≤ 20 张、可手动执行）转存并回填 s3_key、sha256、宽高；临时故障退避重试共 6 次，内网地址、非图片、4xx 直接 FAILED；同一内容只存一份，后到的素材记 `duplicate_of`（不合并行，授权各自保留）。开关沿用 `agent.assets`（关闭时只入队不转存）。
  - **dev 核对（`002faaa`，2026-11-19，总控执行，日志 `~/.cache/shop-spi/tmp/G1b/devcheck-002faaa.log`）**：迁移 9358 已执行、`agent.assets` 打开；插入两条测试素材：公网图转存 DONE（`assets/<sha256>.png`，544×184，sha256 落库），经 MinIO 公开地址匿名 GET 200 `image/png`；内网地址 `http://minio:9000/...` 直接 FAILED / `BLOCKED_ADDRESS`（worker 日志「gave up attempts=1」，不重试）；私有前缀对照匿名 GET 403。测试素材核对后已删。
  - **上线前配置**：生产 CloudFront 暴露 `assets/*`（与 `product/*` 同规则，Terraform 推后时一并做）。
  - **遗留**：后台素材列表不显示转存状态与重复关系（api 有 `rehostStatus`、`duplicateOf`，后台响应未加，避免改 OpenAPI）；FAILED 后不自动再试。
- **G2 帖子生成、编辑、审核、排期**（2026-11-19，PR #120，设计变更 platform-spi #710–#723）：新模块 `modules/growth`。运营在「营销与导购 → 社媒帖子」选主题、引用商品、活动与目标平台，AI（营销员 marketer，经 `AiCompletionApi`，提示词 `growth-creative/v1`）生成一篇创意与各平台变体（AI 不可用时给空白变体）；每个变体一个短链（`utm_content = pv_<变体 id 的 base36>`；Pinterest 帖子链接为商品页 + UTM，Instagram / TikTok 正文不放链接）。编辑页：文案（按平台口径计字数）、红线高亮、话题标签、素材（只能引用授权含社媒的，经 G1 `AssetApi`）、模板出图（买家站 next/og，`/api/internal/post-template/`，HMAC 签名，存公开前缀 `assets/` 并登记为自有素材）、平台预览。自动检查（红线、价格与售价或划线价一致、在售且可售 ≥ 20、平台限制、素材授权、账号）通过才能提交审核；**审核通过才写入发布队列** `grw_publish_task`（唯一写入器，SQL 核对已审核通过 + ArchUnit），同一商品各平台错开 ≥ 2 小时，新账号 21 天预热期只人工发；审核通过后再改任何内容回到草稿、撤出队列；后台撤销或收窄素材授权时受影响的未发布帖子置回草稿。权限 `growth:read` / `growth:edit` / `growth:review` / `growth:account`（自营运营预置）。开关 `growth.enabled`、`growth.ai-creative` 默认关。
  - **与卡的差异**：动作网关（N2，PR #92）未合并，审核先做在 growth 内（权限 growth:review，人工审核即执行），**接入网关与 post.publish L1 策略为遗留**（#714）；出图路由放 `/api/internal/` 而不是 `_render`（下划线目录在 App Router 里不参与路由，#718）。
  - **上线前配置**：打开 `growth.enabled`、`growth.ai-creative`（另需 `agent.ai`、`agent.assets`、`agent.content-guard`）；在「社媒账号」登记官方账号；新部署的密钥 `GROWTH_RENDER_KEY` 由部署脚本自动生成。
  - **给 G3**（#722）：图片用素材的对象地址（G1b 已把外部原图转存到 `assets/`，出图也在 `assets/`；转存未完成的素材只有原地址，发布前须确认已转存）；执行 `grw_publish_task` 时发布前重跑自动检查，MANUAL 任务只提醒人工发。
  - **dev 核对（`b370b42`，2026-11-20，脚本 `~/.cache/shop-spi/tmp/G2/devcheck.py`、日志 `devcheck.log`、截图 `admin-posts.png`、`admin-post-editor.png`）**：迁移 9359–9362 已执行；dev 已打开 `growth.enabled`、`growth.ai-creative`（`agent.ai`、`agent.assets`、`agent.content-guard` 早已打开），`renderAvailable = true`（部署脚本已生成 `GROWTH_RENDER_KEY`）。在后台接口上：建活动 `dev2026_g2`、Pinterest 与 X 账号 → 引用一个可售 ≥ 25 的商品生成帖子（AI = claude-mock，aiStatus OK）→ 两个变体各一个短链（utm_content 各不相同、utm_campaign = dev2026_g2）、草稿没有发布任务、直接排期被拒 GRW_NOT_APPROVED → Pinterest 变体模板出图 price-badge 2:3（买家站 next/og 实际渲染 1000×1500，存 `assets/<sha256>.png`，价格角标为商品当前售价）并保存 → X 变体写「FDA approved and the best pick. Only today!」提交被拒 GRW_CONTENT_VIOLATION（认证声明、违禁词、虚假紧迫感三条说明）→ 改文案后自动检查通过 → 提交（IN_REVIEW，仍无任务）→ 审核通过（SCHEDULED）→ 改排期 2026-12-01 17:00 UTC：两个 PENDING 任务 17:00 / 19:00（错开 2 小时）。全部 15 项通过。Playwright 打开社媒帖子列表、帖子编辑页（预览图、短链、发布任务 PENDING、改排期按钮）、社媒账号、引流活动，无页面错误。
- **G3 社媒发布执行**（2026-11-20，PR #125，设计变更 platform-spi #740–#753）：新契约 `spi/shop-spi-publish`（`PublisherProvider` + 指标 / 删帖 / 账号授权可选端口）与 TCK（`PublisherProviderTck`，内存参照实现 `plugin-publish-memory` 0 跳过）；接入包 `plugins/shop-plugin-publish-ayrshare`（**主用**，先查后发）、`shop-plugin-publish-zernio`（**备用**，Idempotency-Key），两包 TCK 全过；本地模拟服务 `ayrshare-mock`（dev 12118 / staging 22118）、`zernio-mock`（12119 / 22119），带假授权页。growth 的 worker 任务 `growth.publish-due`（每分钟）执行审核通过的发布任务：发布前重跑自动检查、素材只用 `assets/` 公开地址（转存中顺延）、每账号每洛杉矶业务日上限 = min(daily_cap, 平台配额一半)（到上限顺延到次日同一时刻）、按主备顺序发布，**主用没发出 / 限流 / 鉴权 / 未连接该账号时切到备用，已发出但结果未定（5xx、超时）只在同一家重试**（防重复发帖），内容被拒不重试、发 `PostPublishFailed`；结果回写变体（外部帖子 id、链接、提供方、发出时间）；新账号预热期的 MANUAL 任务到点只提醒（工作台待办「社媒帖子待人工发布」），人工发出后在帖子编辑页登记链接；`growth.metrics-pull`（每天 05:40）写 `grw_post_metrics`。后台「社媒账号 → 授权管理」：经聚合服务的连接页面授权（Zernio 回调自动完成；Ayrshare Premium 在其后台连接后点「同步授权状态」），**令牌不落库**（`grw_account_link` 只存聚合服务的账号引用），API key 只经 `secret:` 引用。开关 `growth.publish`、`growth.publish.<平台>` 默认关。
  - **与卡的差异**：按总控派工不做 Pinterest 直连与 G3-1 可写凭证（Pinterest 也经聚合服务）；模拟服务拆成两个；收件箱（N2）未合并，失败通知改为事件 + 工作台待办，**`post.publish` L1 策略与收件箱为遗留，等 N2**；按篇计费的月度预算未做（两家都是订阅制，等 R7）。
  - **对模拟服务通过，待 Ayrshare / Zernio 账号到位后复演**：①开通 Ayrshare Premium 与 Zernio，secrets 文件放 `SHOP_SECRET_<环境>_PUBLISH_AYRSHARE_API_KEY`、`SHOP_SECRET_<环境>_PUBLISH_ZERNIO_API_KEY`，把 `AYRSHARE_BASE_URL` / `AYRSHARE_CONNECT_URL` / `ZERNIO_BASE_URL` **显式设成官方地址**（不能留空：compose 用 `${VAR:-默认}`，变量为空时回落到 mock 地址；compose.yaml 第 158 行注释同样有误，待下次改 compose 时一并更正）、`*_API_KEY_REF=secret:<环境>/publish/<服务>/api-key`、`ZERNIO_PROFILE_ID`；②Pinterest、Instagram、Facebook、TikTok 测试账号在两家各连接一次，后台「同步授权状态」；③在 dev 各发一条，核对回执、链接与次日指标；④**先核对**（模拟服务按假设实现）：Ayrshare 重复 idempotencyKey 的返回码与 `/history` 是否带回 notes（包的先查后发依赖它）、`tikTokOptions` 草稿字段、Premium 档 `/user` 能否列账号；Zernio Pinterest 的 board 选择与 `platformSpecificData` 链接字段；⑤上线前两周主备对比试用（同一批帖子分别经两家发，比较成功率、TikTok 是否直接公开、图片比例处理、状态与指标），再定主备顺序（`application.yml` 的 `publish.providers` 顺序）。
  - **dev 核对（`87d64eb`，2026-11-20，对 ayrshare-mock / zernio-mock；脚本 `~/.cache/shop-spi/tmp/G3/devcheck.py`、日志 `devcheck.log`、截图 `admin-account-links.png`、`admin-post-published.png`）**：web / worker 启动日志 `SPI package publish-ayrshare … active`、`publish-zernio … active`，两个模拟服务 healthy；迁移 9373–9374 已执行。dev 已打开 `growth.publish`、`growth.publish.pinterest`、`growth.publish.facebook`。后台接口：Pinterest 账号「同步授权状态」两家都已授权；Facebook 账号经 Zernio 连接链接 → 假授权页 302 回 `localhost:8001/growth/accounts?link=…&provider=zernio&state=…` → 完成后已授权，`grw_account_link` 无令牌列。**审核 → 到点发布 → 回写链接**：建帖（模板出图 2:3）→ 提交（没有发布任务）→ 审核通过（到期 = 现在）→ worker `growth.publish-due` 约 20–30 秒内经主用 Ayrshare 发出，变体回写 PUBLISHED、外部帖子 id、`https://pinterest.example.com/…` 链接与发出时间，帖子 PUBLISHED；ayrshare-mock 里该变体只有 1 条，带商品页链接（UTM `pv_…`）与 `assets/` 图片。**主用失败切备用**：ayrshare-mock 注入 401 后再发一帖 → 由 Zernio 发出（providerCode zernio），主用没有该变体。全部 13 项通过。Playwright 打开「社媒账号 → 授权管理」（主用 / 备用、已授权）与帖子编辑页「发布结果」（已发布、平台帖子链接），无页面错误。第一次跑脚本时为演示连接链接清空了 zernio-mock 的账号，导致第二帖主用 401 后备用报「账号未连接」→ 任务 FAILED（AUTH）、Zernio 授权置需重新授权，符合设计；脚本改为先恢复模拟账号后重跑通过。**待 Ayrshare / Zernio 账号到位后复演**（清单见上）。
  - **需要你决定**：Ayrshare Premium 没有连接链接接口（Profile-Key / generateJWT 只在 Launch、Business 档），账号只能在 Ayrshare 后台连接，平台同步状态；够用就保持 Premium，要在我们后台一键授权需升 Business 档。
  - **上线前配置**：打开 `growth.publish` 并按平台逐个打开 `growth.publish.pinterest` 等（新账号先过 21 天预热）；每个账号在「授权管理」里两家都显示「已授权」。
  - **给 G4**：发布结果在 `grw_post_variant`（external_url、published_at、provider_code）与 `grw_publish_task`（状态、published_at）；指标在 `grw_post_metrics`（每天一行累计值）；暂停联动删除任务时只删 PENDING，执行中的任务遇到帖子 PAUSED 会自己取消；需要「已发布」事件时在 `events.growth` 追加。
- **G4 引流联动与效果**（2026-11-20，PR #133，设计变更 platform-spi #754–#762）：①**商品不可售暂停排期帖**：growth 订阅 `OfferChanged`（下架、禁售）与 `StockChanged`（无货），按商品重判后把引用它、已审核通过的帖子置「已暂停」（记原因），未执行的发布任务撤出；恢复可售只在工作台提示「暂停的社媒帖子可重新排期」，运营在帖子编辑页点「重新排期」（重跑检查后写回任务），不自动恢复。②**link-in-bio**：买家站 `/bio`、`/bio/{账号名}`（主站与 go. 站点都可访问），条目是追踪短链；Instagram / TikTok 帖子发出后自动置顶 14 天，后台「社媒账号 → 主页链接」可手工添加；下架或无货商品的条目自动隐藏。③**帖子效果**：「社媒帖子」页头「帖子效果」按帖子 / 变体看曝光、互动、短链点击、访问、订单、销售额、毛利与券兑换（来自流量分析日汇总与平台指标），`PostPerformanceApi` 同时给 X4 帖子互动回流用。④**渠道券码**：帖子编辑页「渠道券」按券模板为每个变体生成一个公开码（总 200 次、模板须每人限 1），码写进文案，兑换次数归到帖子。四个功能的开关 `growth.offer-pause`、`growth.bio`、`growth.channel-coupon` 默认关（帖子效果随 `growth.enabled`）。
  - **与卡的差异**：动作网关（N2）未合并，恢复建议写工作台待办、重新排期为人工确认即执行，接入收件箱为遗留；未执行任务置「已取消」而不是删除；短链点击取流量分析内容层级（不按短链 id 另查）；券批次号改为 `grw-<变体 id>`（promotion 批次号最长 32 位）；买家站 bio 页运行时渲染 + 5 分钟缓存（构建期没有后端）；帖子效果与主页链接两页不进左侧菜单（`menu.test.tsx` 精确断言），从页头进入。顺带修了 G2 改排期后任务版本落后、执行器会取消任务的问题（#756）。开工核对 G4-1 发现：供应链的成本上涨暂停（`SupplierCostChanged.paused`）与供应商下架（`SupplierProductDelisted`）一期没有消费方、**不会让 offer 下架**，引流已另订阅这两个事件直接暂停帖子；但 offer 本身仍在售（商品 / 计价侧的空缺，请总控知悉，#755）。
  - **上线前配置**：生产按需打开 `growth.offer-pause`（建议随 `growth.publish` 一起开）、`growth.bio`、`growth.channel-coupon`；在 Instagram / TikTok 主页简介里填 `https://go.{基础域名}/bio/{账号名}`（或主站 `/bio/{账号名}`）；渠道券在营销中心建「发码领取、每人限 1、有效期 7–14 天」的券模板，填到引流活动的券规则或编辑页。
  - **dev 核对（`58cd824`，2026-11-21，总控执行，脚本 `~/.cache/shop-spi/tmp/G4/devcheck.py`、日志 `devcheck-run2.log`）**：13 / 13 通过。三个开关临时打开、结束恢复关闭。下架商品 → 引用它的排期帖 PAUSED（原因 `OFF_SHELF:<商品>`）、任务 CANCELLED，另一商品的帖子不受影响；重新上架只给恢复建议（仍 PAUSED），重新排期后 SCHEDULED / PENDING；Instagram 帖子人工登记发布后主页链接自动置顶该变体短链，买家接口两条短链、`s-maxage=300`，买家站 `/bio/{handle}`、`/bio` 200；商品下架后其条目隐藏、手工条目仍在；渠道券码每变体一个（重复生成不变、写进文案，营销侧 PUBLIC 200 次）；帖子效果报表能按帖子取到。脚本第一版 SQL 未给券码加引号（脚本问题，已修后重跑）。
  - **遗留**：N2 合并后恢复建议改收件箱；X4 / X1 接入 `PostPerformanceApi`（#673 ②，selection 侧）；ONE_TIME 批量码（更强防护）未做；「帖子效果」已进菜单（#763，PR #135），主页链接页按账号从社媒账号页进入。供应商下架 / 成本暂停时 offer 仍在售的空缺（#755）由 S10 处理。
- **C2 单机防洪**（2026-11-17，PR #47，设计变更 platform-spi #111）：网关把买家站动态请求分成浏览桶与交易桶（全站合计，`www` 与旧端口 8000 共用），浏览打满时页面返回稍后重试页、接口返回 JSON 429（带 `Retry-After`），交易仍放行。缺省 100r/s / 200r/s 是按本机压测拐点推算的保守值，类生产压测后按 `docs/runbook/prod-docker.md`「防洪」重定。
- **泳道 B（bmf 仓库）已完成**：P2 基线（bmf master `cf84822`）、P4 制品分发（PR #44）、B1 继承与查找（`0b00048`）、B2 类加载与打包（`97b8c15`）、platform-spi #101 传递依赖外溢（`6fc4dcf`）、B3 故障隔离（`cdd92c5`）、B4 提供方与配置（`efa086b`）、共享白名单收窄（#106，`e43fbbe`）、B5 调用器与观测（`14dd037`，platform-spi #107）、B6 发布 1.2.0（`5254028`，tag `v1.2.0`，#108）；bmf master `5254028` 上 `mvn -B clean verify` 267 个测试全过（0 失败 0 跳过）。基线 `~/works/bmf/docs/baseline-2026-11.md`，全部配置项与迁移说明见 bmf `README.md`「配置」「从 1.1 迁移」。
  - **制品**：`com.yuanyuan:bmf:1.2.0`、`bmf-plugin-manager:1.2.0`、`bmf-repackage-maven-plugin:1.2.0` 在 `repo.yangdy.com/releases`（shopping 根 pom 已声明，匿名可读）；空 settings + 空本地仓库下 shopping 能解析。`bmf`、`bmf-plugin-manager` 运行时依赖不含第三方库（#101）：Spring、SLF4J、jakarta.annotation 由 shopping 提供；transmittable-thread-local 只在 `useTransmittableThreadLocal=true` 时需要（R1 不开）。
  - B4 是新增 API（`com.yuanyuan.bmf.config`、`com.yuanyuan.bmf.provider`），shopping 侧在 R 泳道接配置源（配置文件 + `sys_config`）与业务校验。
  - B5：`SpiInvoker` 内部建议持有一个 `ExtensionInvoker.builder()` 实例（不用全局 `BmfInvoker`），选择器传 `new ManagedBusinessPluginSelector(pluginManager)`；指标 `shop.spi.calls{spi, plugin, biz, outcome}` / `shop.spi.duration` 用 `InvocationListener`（`event.spi()`、`pluginName()`、`bizCode()`、`outcome()`、`durationNanos()`）。熔断用 `InvocationGuard`（可继承 `DefaultInvocationGuard(BmfOptions)` 覆盖 `beforeInvoke` / `afterInvoke`），经 builder 的 `invocationGuard(...)` 传入。
  - **R1 接入时要打开的 bmf 开关**（bmf 新行为几乎都缺省关闭，少一项就是 1.1 的行为）。**注意生效范围**：B5 只让执行器与 `DefaultInvocationGuard` 读调用器实例的参数，其余地方仍读进程级参数，所以分两组配：
    - **调用器实例参数**（`ExtensionInvoker.builder().parameter(...)`；实例不读 `bmf.properties`）：`bizCodeHierarchy=domain`、`scenarioFallback=true`（B1）；`invocationTimeoutMillis=<默认超时>`、`maxConcurrentPerPlugin=<每包上限>`、`wrapInvocationErrors=true`（B3；超时可按 `invocationTimeoutMillis.<扩展点 code>`、上限可按 `maxConcurrentPerPlugin.<业务包名>` 覆盖）；`selectionCache=true`（B5；前提是实现与业务包只按业务身份与场景匹配，不覆盖 `Spi#isSupport` / `isEnabled` 看其它字段）。
    - **进程级参数**（`bmf.properties` 或启动时 `BmfInvoker.setParameters(...)`；插件管理的键也可用系统属性）：`bizCodeHierarchy=domain`（**两边都要配**：无参 `BizInstance.getParent()` 与单参构造的 `BizConfigRegistry(source)` 读进程级；或者 `BizConfigRegistry` 用 `new BizConfigRegistry(source, () -> BizCodeHierarchy.DOMAIN)` 显式传继承方向，否则 `dropship.self.vsmall.2c` 的配置会按 prefix 合并，R1 验收「只有 `vsmall.2c` 配了提供方」那条会失败）；`pluginLoadIsolation=true`（B3，`BaseBusinessPluginLoader` 读进程级；插件管理按包加载，单包失败本来只标该包 FAILED）；`bmf.plugin.manager.enabled=true`、`bmf.plugin.manager.dir=${SHOP_PLUGINS_DIR}`、`bmf.plugin.manager.http.enabled` 保持 false、`bmf.plugin.manager.classLoading=self-first`、`bmf.plugin.manager.sharedPackages=com.yuanyuan.spi,<契约用到的值对象类全名或子包>`（B2；按 platform-spi #3 精确列出 `com.yuanyuan.common` 下的值对象类，不放行整个 `com.yuanyuan.common`；项可写包名或类全名，末尾带点也可以）。
    - **不配**：`scriptEnabled`（缺省 false，即 R1 卡要求的「脚本关闭」）；`useTransmittableThreadLocal`。
    - **自定义防护**：熔断用的 `InvocationGuard` 若继承 `DefaultInvocationGuard`，要用与 builder 相同的参数自建 `BmfOptions.of(...)` 传给它（builder 在 `build()` 里另建自己的 options）；之后用 `updateParameters` 改超时、并发键不会同步到这个 guard，改这些键时重建调用器。
- **R1 运行时**（2026-11-17，PR #58，设计变更 platform-spi #200–#212）：新模块 `spi/shop-spi-runtime`，app 依赖它。`SpiInvoker.provider(契约, BizContext)` 按身份绑定（`shop.biz.identities`，沿身份树继承）或 `.byCode` / `.connection(id)` 定向，回调 `(p, ctx)` 里每个契约方法单独经超时、并发上限（包@连接）、`@SpiOperation` 熔断、类加载器切换、MDC 与指标；`execute` 返回选中的提供方与连接供落单；`firstAccepted`、`isAccepting`；`ext(扩展点, BizContext)` 经 bmf 调用器沿身份链与场景回落。包目录 `SHOP_PLUGINS_DIR`（缺省 `/app/plugins`，镜像里还没有包，R2 补）：非关键包失败只标 FAILED、关键包失败启动失败，健康检查 `spiPlugins`；指标 `shop.spi.calls` / `shop.spi.duration{spi, plugin, biz, outcome}`。凭证引用 `env:A|B` / `secret:<路径>`（读 `SHOP_SECRET_<路径大写>`），`TokenCache` 进程内。上面的 bmf 开关清单已按「实例参数 / 进程级」落到 `SpiRuntimeConfiguration`；插件管理四项改为直接构造（#207）。共享白名单按类放 Money、Quantity（关闭 #3）。依赖树：app 新增 `com.yuanyuan:bmf`、`bmf-plugin-manager` 与 shop-spi-runtime，无其他第三方库。
- **R2 包的构建与镜像**（2026-11-17，PR #63，设计变更 platform-spi #213–#219）：新目录 `plugins/`（父 POM `shop-plugins-parent`，打包 profile 以包里有 `BusinessPlugin` 服务登记为激活条件；包模块只设 `plugin.code`），产物 `target/plugin/<code>-<版本>/` 与挂成 `type=zip` 制品的 zip；模板包 `plugins/_template`（code `template`，空 `BusinessPlugin` + 只实现 `CapabilityProvider` 的提供方 + `TemplatePackageTckTest`，「如何新建一个包」见 `plugins/CLAUDE.md`）**进镜像**作为加载探针。镜像构建经 `scripts/collect-plugins.sh` 把 `plugins/` 下全部包拷进 `/app/plugins`，门禁 images 一道用 `scripts/ci/check-image-plugins.sh` 核对。app 的 `SpiRuntimeIsolationIntegrationTest` 改为以 zip 制品接入（W5-4，替代 #212 的 type=pom）。`secret:<路径>` 凭证：secrets 文件里的 `SHOP_SECRET_*` 由部署脚本过滤成 env 文件、compose `env_file` 注入（runbook `docs/runbook/spi-plugins.md`）。本机调试叠加 `deploy/compose.plugins-local.yaml`。
- **R5 门禁与契约测试骨架**（2026-11-17，PR #64，设计变更 platform-spi #230–#238）：`plugins/pom.xml` 的 profile `bmf-plugin-package`（覆盖 `plugins/` 与 `spi/test-plugins/`）加 Enforcer `plugin-dependencies`（非 test 范围的 `com.yuanyuan` 依赖只放行 `shop-spi-*`、`shop-common-core`、`bmf`，禁 `shop-spi-runtime` 与非 test 范围的 `shop-spi-tck`）与 TCK：新模块 `spi/shop-spi-tck` 的基类 `PackageTck`，包写一个 `*TckTest` 子类，package 之后的 `plugin-tck` 执行只跑它并读产物目录的真实清单，没有 `*TckTest` 的包构建失败。检查清单、服务登记、BusinessPlugin、包根命名空间 `com.yuanyuan.plugin|scene|testplugin.<名>`、ArchUnit 依赖（只许契约、Money、Quantity、common.model、bmf、第三方）、描述、契约版本范围（实现的契约必须在 `spiRequires` 声明）、能力声明与端口一致（契约 TCK 交出 `ContractSpec`）。semgrep `spi-package-sandbox` 四条（exit、线程、按名反射平台类、压制访问检查）；app ArchUnit「平台模块不得引用任何包里的类」。各规则的违规夹具见 #231、`PackageChecksTest`、`.semgrep/spi-package-sandbox.java`、`fixture.arch.trade.application.PluginLeak`。**给后续**：M、S2、N1 每个带可选能力的契约在 `shop-spi-tck` 的 `com.yuanyuan.spi.tck.<能力>` 下写 `<契约>Tck extends PackageTck`（覆盖 `contractSpecs()`），`@SpiContract.capability` 须等于契约 artifactId 去掉 `shop-spi-`；TCK 跑在测试 classpath 上查不出漏列的 `privateArtifacts`，真实接入包要另加一条从 zip 加载的集成用例（照 `SpiRuntimeIsolationIntegrationTest`）。R3 / R4：包实现的扩展点接口须在 `com.yuanyuan.spi.*` 下（`com.yuanyuan.common.ext` 不在共享白名单，TCK 依赖检查会失败）；平台默认包属于平台代码，不要放在 plugin / scene / testplugin 命名空间；场景包父 POM 链到 `plugins/pom.xml`。R6：web-admin 只经 `SpiInvoker.packages()` / `SpiPackages.disable` 操作包。
- **M5 支付迁成接入包**（2026-11-18 编码完成：PR #67 契约、TCK、两个接入包、旧实现模块与切换开关；PR #71 连接落单、退款回原连接、开关预置为 1；设计变更 platform-spi #840–#856，卡 `docs/plans/platform-spi-wave5.md` M5）。
  - **dev 核对（`bd1b4be`，2026-11-18）**：web / worker 启动日志 `SPI package payment-stripe` / `payment-paypal` ACTIVE；`spi.cutover.payment` = 1；`scripts/demo/e2e/payment_flows.py --fast-label` **54 / 54**（走接入包，日志 `~/.cache/shop-spi/logs/m5-payment_flows-bd1b4be.log`）；演示新建的 PayPal 钱包订单、capture、退款在 `payment_connection_binding` 里都绑到 `paypal-vsmall`，近 2 小时退款单 `connection_id` 全部为 `paypal-vsmall`。stripe-java 在镜像里两处：`/app/plugins/payment-stripe-*/lib/` 与 `/app/BOOT-INF/lib/`（旧实现模块，MC 删除后应为 0）。
  - **未在 dev 复跑**（OTP 限频）：`reverse_flows.py`、`gap_flows.py`、`oversell.py`、`iteration-5/paypal.py`、`iteration-3.py`；本地已以开关为 1 跑过 PaymentFlow、PayPalFlow、TradeChain、DisputeChain 集成测试全过。下一个排到 dev 演示的任务顺带跑。
  - **Stripe 测试模式复演**：待用户提供 Stripe 测试 key 后按 `docs/runbook/stripe-test-mode.md` 复演（开关 1、0 各一遍），之前只记「对 stripe-mock 通过」。
  - **staging 运行一周的观察项**（随 12/11 前后的 staging 部署开始，每天看一次记在这里）：①支付成功率与切换前持平、处理中超过 15 分钟的尝试为 0；②`shop.spi.calls{spi="PaymentProvider", outcome!="success"}`、`shop_payment_channel_errors_total` 日计数不升，`shop_channel_breaker_state{channel=~"stripe|paypal"}` 无打开；③webhook 验签失败为 0、事件处理延迟不升；④退款失败或进待办为 0，退款单 `connection_id` 与原交易一致（`refund_order` 与 `pay_transaction` 按 `txn_no` 关联，同模块）；⑤`payment.reconcile` 每天跑完、无新增未解释差异；⑥`spiPlugins` 中两个支付包 UP，metaspace 与线程数不单调上涨；⑦`createPayment`、`confirm` 的 p95 不高于切换前加 100 毫秒；⑧周中切换演练一次：有在途支付（停在 3DS）与在途退款时翻成 0 完成，再翻回 1 跑 `payment_flows.py --only L02 --only L03`，无重复扣款与重复退款。
  - **请总控确认**：platform-spi #853 渠道命令不加 bizCode（A7 规范构造器守护与卡冲突，按站点身份选连接，一期结果相同）；#856 运行时加 `registerBreaker`（R1 模块只加方法）。
  - **下一步**：staging 观察一周无异常后派 MC：删 `channel/channel-payment-legacy`、开关 `spi.cutover.payment`、`@LegacyImpl` 与线格式对比 / 切换测试里的旧路径用例，验「依赖树与镜像里 stripe-java 只在包目录」。
- **M1 消息迁成接入包**（2026-11-18，PR #79，设计变更 platform-spi #860–#869，#866 的一处断言改写用户 2026-11-18 批准，已合并）：契约 `spi/shop-spi-messaging`（`MessagingProvider`：邮件、短信两个可选端口，`SendOutcome.Accepted / Rejected`）、消息 TCK `com.yuanyuan.spi.tck.messaging.MessagingProviderTck` 与脚本化 SMTP `SmtpStubServer`、接入包 `plugins/shop-plugin-messaging-smtp`（包 `messaging-smtp`、提供方 `smtp`、非关键；JavaMail 四个坐标是包的私有依赖，平台依赖树里 angus-mail / jakarta.mail 为 0）。channel-messaging 留作编排层：`MessageDispatcher`、`ChannelProvider`、`RoutingMessageDispatcher`、指标 `shop_messaging_send_total` 不变，新增 `MessagingSpiAdapter`（站点身份 + 路由 code 经运行时调包；拒绝 → CHANNEL_EMAIL_REJECTED，任何 SPI 故障含包不可用 → 临时故障进重投）。绑定在根身份 `2c`，连接 `smtp-main` 的取值仍来自 `spring.mail.*` 与 `MAIL_*` 环境变量（部署配置不用改）。不保留旧实现、无开关、无迁移（W5-1）。
  - **dev 核对（`99d3cd6`，2026-11-18）**：web / worker 启动日志 `SPI package messaging-smtp 0.1.0-SNAPSHOT active, providers [SmtpMessagingProvider:smtp]`、`message channel route: email -> smtp`；镜像 `/app/plugins/messaging-smtp-0.1.0-SNAPSHOT/lib/` 为 angus-mail 2.0.5、jakarta.mail-api 2.1.5、jakarta.activation-api 2.1.4、angus-activation 2.0.3；`scripts/demo/iteration-6/mail-templates.py` 到 Mailpit 逐封核对 **97 / 97**；`scripts/demo/e2e/gap_flows.py --fast-label` **75 / 75**（第一轮 INR / RLF / RTX / TAX 四个场景付款被风控拒绝 PAY_RISK_REJECTED：紧接 mail-templates 跑，Redis 里同 IP / 设备的 pay:fail 测试累积计数已到阈值，与本卡无关；按 mail-templates 的做法只删 pay:fail / pay:block 后重跑全过）。日志 `~/.cache/shop-spi/logs/m1-*-99d3cd6*.log`。
  - **staging 观察项**：`shop_messaging_send_total{outcome=error|rejected}` 日计数不高于切换前一周；发送日志 FAILED 率不变；staging Mailpit 每天能收到演示邮件；`spiPlugins` 健康检查里 `messaging-smtp` 为 ACTIVE。
  - **本机直接跑 jar**（`java -jar app/target/shop-app.jar`）时要设 `SHOP_PLUGINS_DIR` 指向 `scripts/collect-plugins.sh` 收集的目录，否则没有 SMTP 包，邮件一律按临时故障重投（镜像与 compose 部署不受影响）。
- **M4 税迁成接入包**（2026-11-18，PR #75，设计变更 platform-spi #820–#829）：契约 `spi/shop-spi-tax`（`TaxEngineProvider`：计算端口必备、交易端口可选）、shop-spi-base 加 `Address`（M3 复用）、税务 TCK `com.yuanyuan.spi.tck.tax.TaxEngineProviderTck`、接入包 `plugins/shop-plugin-tax-stripe`（包 `tax-stripe`、提供方 `stripe-tax`、非关键，JDK HttpClient），平台不再有 Stripe Tax 适配器类（channel-tax jar 里 `StripeTaxClient` 由 4 个类变 0，ArchUnit 守住）。`channel-tax` 留作编排层：`TaxProvider` 门面签名不变，`TaxProviderService` 经 `TaxEngine`（`SpiTaxEngine` 调包）计税，备用税率表（含 PR 11.5%）是平台默认实现 `FallbackTaxEngineProvider`、进程内直接调用——引擎不可用、熔断打开、包被停用或加载失败时照样收单。不保留旧实现、没有开关（W5-1）；熔断 `stripe-tax` 由运行时执行、名字与告警不变。线格式与迁移前录制的样本逐项相同。
  - **回退**：关 `tax.stripe` 或在「扩展与接入」停用 `tax-stripe`（都按备用税率收单，停用包时税务降级告警照常）；再不行回退 PR。
- **M3 物流迁成接入包**（2026-11-18，PR #80，设计变更 platform-spi #870–#879、#890）：契约 `spi/shop-spi-logistics`（`ShippingProvider`：比价、面单、轨迹、交接、地址校验五个可选端口与必备 webhook 端口；寄收件人用 `ShippingParty` 包住 M4 的 `Address`）、物流 TCK `com.yuanyuan.spi.tck.logistics.ShippingProviderTck`、接入包 `plugins/shop-plugin-logistics-easypost`（包 `logistics-easypost`、提供方 `easypost`、非关键，JDK HttpClient），平台不再有 EasyPost 类（ArchUnit 守住）。`channel-logistics` 留作编排层：`ChannelLogisticsApi`、`AddressVerifier` 门面签名不变，先登记后购买、重试前查已购、webhook 收件箱、承运商映射表留在平台（映射每次调用下发给包）；地址校验本地桩是平台默认实现。熔断 `easypost` 只挡比价与购买、`easypost-address` 挡地址校验，名字与告警不变、启动即注册。webhook 新路径 `/webhooks/logistics/{code}/{connectionId}`，旧路径保留。不保留旧实现、没有开关（W5-1），没有新迁移。线格式与迁移前录制的样本逐项相同。
  - **回退**：只能回退 PR；在「扩展与接入」停用 `logistics-easypost` 是降级（打单进重试与待办、地址校验跳过），不是修复。
  - **请总控确认**：platform-spi #872②（地址校验 4xx 保持「抛不可用、不计熔断」，卡写的「返回结果」与现有断言冲突）、#879②（三个熔断 / 超时测试搬到 app 后的构造与个别断言写法）。派工号段 #840–#859 已被 M5 占用，#860–#869 被 M1 占用，本卡用 #870–#879 与 #890。
  - **上线前配置**：EasyPost 正式账号开通时在 EasyPost 后台登记 webhook 新路径 `https://hooks.{base}/webhooks/logistics/easypost/easypost-main`（旧路径仍可用）。dev 地址校验是本地桩，经包的地址校验只有 app 测试覆盖。
  - **请总控确认**：`TaxPromotionIntegrationTest`、`TaxProviderServiceTest` 因 `StripeTaxClient` 离开平台改了构造与断言写法（含义不变，#828 ③④）；`TaxCircuitBreakerTest` 搬到 app。
  - **staging 观察项**（同 wave5 M4 卡）：staging 的 `tax.stripe` 须打开；`shop_tax_fallback_total{stripe_enabled="true"}` 日计数不高于切换前、`tax_transaction` PENDING 超过 1 小时为 0、`shop_channel_breaker_state{channel="stripe-tax"}` 无打开、计价 p95 不高于切换前 + 50 毫秒。
- **M2 客服工具迁成接入包**（2026-11-18，PR #81，设计变更 platform-spi #880–#889）：契约 `spi/shop-spi-support`（`SupportToolProvider`：webhook 端口必备、工单端口可选）、TCK `com.yuanyuan.spi.tck.support.SupportToolProviderTck`、接入包 `plugins/shop-plugin-support-stub`（包 `support-stub`、提供方 `stub`、非关键）。`channel-open` 留作编排层（按 provider 路由与 support_tool_call_log、收件箱与 ChannelTicketEvent、保留期任务），`SupportToolApi` / `SupportWebhookApi` 签名不变，库里与对外的 provider 仍是大写 `STUB`。webhook 新路径 `/webhooks/support/{code}/{连接 id}`，旧路径保留为默认连接的别名。不保留旧实现、没有开关、没有迁移（W5-1）；Turnstile 不迁（M2-2）。
  - **回退**：在「扩展与接入」停用 `support-stub` 不是回退（停用后 webhook 503、工具重投，回写记 FAILED）；出问题回退 PR。
  - **演示**：`scripts/demo/e2e/support_webhook.py`（dev，不登录、不受 OTP 限频）。
  - **staging 观察项**（同 wave5 M2 卡）：`open_webhook_inbox` 无新增验签失败（除演示脚本那一条）；`support_tool_call_log` 每日调用量与切换前持平、没有 FAILED。
- **R3 现有扩展点迁到新运行时**（2026-11-17，设计变更 platform-spi #250–#259）：扩展点声明搬到 shop-spi-base `com.yuanyuan.spi.ext`（`@ExtensionPointSpec` 加 `timeoutMs` 缺省 100、`inTransaction` 缺省 true），`TagContext` 并入 `BizContext`（场景 + 单列的属性，`ExtFacts` 组装），匹配表达式加 `biz:<身份>`。`ExtensionExecutor` 搬到 shop-spi-runtime `com.yuanyuan.spi.runtime.ext`，类名与 first / all / reduce 保留、内部经 `SpiInvoker.ext`；13 个平台实现改继承 `PlatformExtension`（bmf `BizExt`），统一注册为挂根身份 `2c` 的平台默认包（bmf 包名 `platform`，不设并发上限）。`inTransaction = true` 在调用线程上执行、返回后判定超时（事务内不能中断），超时按失败策略处理；`FulfillmentHandler` 写库，超时 30 秒。调用点按单据 `biz_code` 传身份（还没有单据时 `BizIdentityApi.forExtensions` 按商家与履约形态推算；通知订单摘要新增 bizCode）。业务扩展调用器关闭 bmf 选择缓存（属性不在缓存键里）；`shop.extension.*` 指标保留一个版本；bmf 选择日志降到 ERROR、执行日志只滤掉逐次的「No Runners found」（超时 WARN 保留）。**给 R4**：场景包实现挂在根身份同一级时与平台默认实现一起执行（全部 / 归并）；包里的实现不能继承 `PlatformExtension`（在 runtime），按 `@Extension` 匹配需要运行时为包实现补同样的翻译，或用 bmf `@Scenario` + 场景字符串（`tag:plat.oversize` 等，与 `ExtFacts` 同口径）；冲突校验可读 `PlatformDefaultPackage` 的排序口径（priority × 2 + 商家条件）。**给 R6**：`SpiInvoker.packages()` 只列包目录加载的包，平台默认包 `platform` 不在里面；包列表要显示它须另取 `PlatformDefaultPackage`（Spring bean）。
- **R6 后台「平台配置 → 扩展与接入」**（2026-11-17，PR #70，设计变更 platform-spi #270–#279）：web-admin `SpiAdminController`（`/api/admin/v1/spi`）与 admin-web 新菜单组「平台配置」。扩展包页：编码、类型、版本、状态、最近错误、本实例近一小时调用量与失败率；启停写 sys_config `spi.packages.disabled`（参数页不列出）与审计，各实例启动时与每 15 秒对齐（`SpiPackageStates`），重启后保持；关键包停用须输入编码。停用后提供方沿身份链改走父身份的绑定（运行时改动，#271）、业务扩展落到父身份或平台默认包。业务身份页：身份树、合并配置逐项来源（只读）、新增与启停身份（有启用中的子身份不能停用）。权限码 `spi:read`、`spi:manage`（运维与管理员）、`biz-identity:manage`（只有管理员）；`/system/biz-identities` 改为 spi:read（关闭 #8）。**遗留**：#209 其余项（sys_config 配置源、配置留痕与回滚、整体校验、按身份停用包）按卡留后续（#279）；近一小时统计是单实例的（#273）。
  - **dev 核对（2026-11-18，dev `2ecb621`）**：管理员经 Playwright 打开「平台配置 → 扩展与接入」：包列表依次为 platform（平台默认，启用、无操作按钮）、payment-paypal、payment-stripe（关键）、template，均为启用。在页面上停用 template（写原因）后，行内状态变为停用；再启用后恢复。sys_config `spi.packages.disabled` 回到空（version 2），operation_log 记了 `spi:package:disable` / `enable` 两条。另经接口停用 template，worker 在 10 秒内按清单停用（日志 `reconciled ... changed [template]`）；重新启用后 worker 也跟上。业务身份页：身份树 2c → vsmall.2c → self.vsmall.2c → credential / dropship / voucher 正确。dropship.self.vsmall.2c 的查找顺序与合并配置正确：`capabilities.payment.providers = stripe,paypal`，两个 connection 项均标「继承自 vsmall.2c」。截图在 `~/.cache/shop-spi/r6-dev/`（本机，不入库）。
- **R4 场景包**（2026-11-18，设计变更 platform-spi #260–#268）：新目录 `scenes/`（父 POM 链到 `plugins/pom.xml`）与三个场景包 `scene-oversize`、`scene-gift`、`scene-lithium`（`com.yuanyuan.scene.<场景>`），大件拆单、礼品单与锂电池的 5 个实现从 trade / fulfillment 移入，平台默认包剩 8 个；`SplitRule`、`PickInstructionExt` 搬到 shop-spi-base `com.yuanyuan.spi.ext.trade` / `.fulfillment`。新契约模块 `spi/shop-spi-scene`：包里唯一的 `ScenePlugin` 声明场景编码与识别规则，实现继承 `SceneExtension`（选中与顺序由运行时绑定，final）。运行时 `ScenePackages` 把场景包挂在根身份上（排在平台默认实现之前），按 `shop.biz.identities.<身份>.scenes` 逐级叠加启用、`-<场景>` 停用；启动校验：配置引用了没加载的场景包、或两个场景包在同一「取第一个」扩展点上同一身份同时启用且没在 `shop.spi.scene-order.<扩展点>` 声明先后时启动失败。app 在根身份 `2c` 启用三者。TCK `ScenePackageTck`。**给后续**：①第一个业务包若挂在子身份上并实现 PickInstructionExt，bmf「找到即停」会让该身份的场景与平台实现都不执行（#264）；②本机 `java -jar` 必须先 `scripts/collect-plugins.sh target/plugins`（配置启用了场景，没有包起不来，#267）；③R6 停用场景包立即生效（选中时查包状态）。
- **C 下一步**：泳道 C 完成；K1 已按 `/go/{code}` 实现短链接口（PR #62）。
- **S2 货源契约与 TCK**（2026-11-18，PR #72，设计变更 platform-spi #306–#315）：新契约模块 `spi/shop-spi-supply`（`SupplierProvider`，必备 `profile()` / `orders()`，可选目录、库存、运费、付款、追踪、索赔、webhook 端口；密封 `SubmitOutcome` 与 11 种 `SupplierEvent`；`AdapterState` 为 JSON 对象且不超过 4 KB；声明自洽校验 `SupplyProfileValidator`）；货源 TCK `com.yuanyuan.spi.tck.supply.SupplierProviderTck`（四个双向端口的 `SPEC` 加 17 个行为用例，故障钩子做不到时跳过并列出）；参照实现测试包 `spi/test-plugins/plugin-supply-memory`（code `test-supply-memory`，25 个 TCK 用例全过）；`ContractDependencyRulesTest` 证明契约模块加 Spring 依赖构建失败。无运行时行为变化。**给 S3**：`modules/supply` 以 compile 依赖 `shop-spi-supply`；集成测试按 `type=zip` 依赖内存测试包（同 app 依赖其他测试包的写法），故障与库存经连接参数控制；没声明 `ORDER_LOOKUP_BY_EXTERNAL_REF` 的提供方结果未知时转人工。**遗留**：契约金额只支持 USD（#315，1688 人民币成本待多币种）。
- **S1 供应商虚拟仓**（2026-11-17，PR #61，设计变更 platform-spi #300–#305）：库存仓类型增加 SUPPLIER（开关 `inventory.supplier-warehouse` 默认关，运营方须平台、不能默认、缺省优先级 500）；可售数只经 `StockManageApi.syncSupplierAvailable` 同步写入（供应链 S3 调用；安全水位默认 max(5 件, 10%)，旧观测时间丢弃，SUPPLIER_SYNC 流水），人工调整单与期初、已出库退货入虚拟仓一律拒绝；虚拟仓不记库存价值（不参与移动加权、出库流水无成本、不发 StockValueChanged）；`WarehouseBrief.type` 带出仓类型，交易落单按子单实际预占仓解析业务身份，虚拟仓子单为 `dropship.self.vsmall.2c`（取代 A3 的 null，#10）。给后续任务：S3 调同步接口时传供应商观测时间与唯一 requestId，`SupplierStockChanged` 不再驱动库存；S6 的直发处理器按发货仓类型 SUPPLIER（`WarehouseBrief.type`）或订单 biz_code 识别；S7 注意 report 账实核对没排除虚拟仓（#302，只影响同一 offer 混放自营仓与虚拟仓）；待定 S1-3（售后选退货入仓避开虚拟仓）仍待总控定归属。上线前需要直发时在后台打开 `inventory.supplier-warehouse`。
- **S3 供应链核心**（2026-11-18 已完成，PR #86、#88，设计变更 platform-spi #320–#347）：新模块 `modules/supply`（20 张 `supply_*` 表，V202612229312；开关与参数 V202612229313，`supply.enabled` / `supply.po.submit` / `supply.sync` 默认关）。第一个 PR（#86）：供应商与连接（连接 id = 运行时 `shop.biz.connections` 的键）、货源登记与绑定（带 product_id）、采购单状态机（17 条边）、路由与换源（只在发货单的虚拟仓内）、提交循环 `supply.po-submit`（结果未知先反查）、取消 `supply.po-cancel`、Webhook 收件箱 `/webhooks/supply/{provider}/{connection}` 与消费 `supply.inbox-consume`、库存同步虚拟仓、发货与承运商映射、11 个 `events.supply` 事件。第二个 PR（#88，#340–#347）：对账 `supply.po-reconcile`、Webhook 健康 `supply.webhook-health`、库存拉取 `supply.stock-pull`、提交 SLA `supply.sla-check`（承诺发货时间已过发 PurchaseOrderDelayed）、异常工单 api（重试 / 换源 / 关闭）与健康 api、目录搜索（实例内缓存 24 小时）。
  - **上线前配置（S3 合并后、S4/S6 之前不要打开）**：部署配置 `shop.biz.connections.<连接>`（provider、凭证引用）→ 后台登记供应商、连接、虚拟仓、绑定 → 依次打开 `supply.enabled`、`supply.sync`、`supply.po.submit`；供应商后台登记回调 `https://hooks.{base}/webhooks/supply/<provider>/<连接>`（域名方式下 compose 已把 `PUBLIC_HOOKS_URL` 传给后端 `shop.supply.webhook-base-url`，Webhook 健康会自动重新登记）。
- **S4 人工供应商**（2026-11-18，PR #93，设计变更 platform-spi #350–#361）：接入包 `plugins/shop-plugin-supply-manual`（包 `supply-manual`、提供方 `manual`、非关键、无状态；能力只有 `PARTIAL_SHIPMENT`，付款线下、不推送；货源 TCK 17 过 8 跳过）。运营录入 `ManualFulfillmentApi`：接单 / 拒单把结果写进采购单续传状态并立即续传（核心照常受理、发 `PurchaseOrderAccepted` 与 `SupplierCostIncurred`，或换源）；录入运单号走与 Webhook 相同的发货登记（承运商从字典选、不经映射），签收兜底；**卡外补充**人工货源库存录入（没有它绑定的商品永远没有可售数，#355）与供应链基础数据的最小后台接口 `/api/admin/v1/supply/{suppliers,source-products,bindings}`（#358，S8 在同一路径扩展）。权限 `supply:operate`（自营运营，V202612229322），开关 `supply.manual`（V202612229323，默认关），后台菜单「供应链 → 人工采购单」。部署配置：身份 `dropship.self.vsmall.2c` 绑定 `[manual]`，连接 `manual-main`。
  - **dev 演示（`16662f5`，2026-11-19）**：web 启动日志 `SPI package supply-manual 0.1.0-SNAPSHOT active, providers [ManualSupplierProvider:manual]`；dev 已打开 `inventory.supplier-warehouse`、`supply.enabled`、`supply.po.submit`、`supply.manual`。`python3 -u scripts/demo/platform-spi/supply_manual.py --fast-label` 第一段 **13 / 13**（后台经 `/api/admin/v1/supply/*` 建人工供应商 MAN882D10 与连接 manual-main、虚拟仓、货源、绑定，录库存 20 → 虚拟仓可售 15、其他仓 0；买家下单支付，子单 `dropship.self.vsmall.2c`、发货仓为虚拟仓；S6 未部署，冷静期内取消、全额退款、无采购单），日志 `~/.cache/shop-spi/logs/s4-supply_manual-16662f5-run2.log`。**第二段（采购单 → 接单 → 运单 → 买家已发货）待 S6**，接口层已由 app `ManualSupplyAdminHttpIntegrationTest` 覆盖。首轮（`…-16662f5.log`）脚本属性名与基类方法同名中止，留下的直发单已由管理员取消退款（CLOSED / FULL，发货单 INTERCEPTED），脚本已修。
  - **给 S6**：交接后人工采购单的整条链路（等待人工 → 接单受理 → 运单 → `SupplierShipmentCreated`，carrierCode 是平台承运商编码）已由 `ManualSupplierFlowIntegrationTest` 覆盖；S6 的 `DropshipFulfillmentIntegrationTest` 可直接用连接 `manual-main`（交接后调 `ManualFulfillmentApi.accept / ship` 推进，不用内存供应商的 webhook）。S6 合并后复跑 `python3 -u scripts/demo/platform-spi/supply_manual.py --fast-label`（脚本按 `delivery_order.supplier_po_no` 列判断 S6，有 S6 时跑完整链路），结果补到这里。S6 合并前 dev 上的直发单会被自营路径自动打单（`ship_mode` 仍是 CARRIER），不要在 dev 留未取消的直发单。
  - **给 S8**：①基础数据接口只有新建与列表、没有页面，修改 / 停用 / 目录搜索 / 候选审核与页面在 S8；②库存录入与按行部分发货只有接口，页面在 S8；③权限暂共用 `supply:operate`，可拆出维护类权限点；④连接 id 全局唯一且须在部署配置登记，每多一家人工供应商就要加一个 `manual-*` 连接（#360），请决定是否让人工提供方共用连接；⑤人工采购单页并入「供应链」菜单组。
  - **上线前配置**：后台建人工供应商（提供方 manual、连接 manual-main、虚拟仓）→ 登记货源与绑定 → 打开 `supply.manual`（另需 S3 的 `supply.enabled`、`supply.po.submit` 与 S1 的 `inventory.supplier-warehouse`；S6 合并前不要在生产打开）。
- **S6 直发接入履约与逆向**（2026-11-19，设计变更 platform-spi #370–#384，PR #101）：分到供应商虚拟仓的发货单为直发（`ship_mode = SUPPLIER`，不打面单），冷静期后由 worker `fulfillment.supplier-handoff` 交给供应链建采购单（开关 `supply.handoff`，默认关）；买家取消经 `interceptDelivery`（已提交的待供应商结果后再退款）、改址经 `updateReceiver` 同步调供应链（提交后不能改的拒绝并提示）；供应商录入运单号后按包裹出库推进并订阅追踪；缺货与超期走现有 FTC 延迟通知；售后事件带原因码，供应商责任的退款 / 补发生成索赔草稿；直发退货寄回默认平台仓。
  - **上线前配置**：在 S3 的开关之后打开 `supply.handoff`（不开则直发单停在待交接，不会被自动打单）。
  - **dev 核对（`8e0cc20`，2026-11-19）**：dev 已经后台打开 `supply.handoff`（`supply_manual.py` 的开关列表里没有它，脚本不会自动打开，dev 保持打开）。①`scripts/demo/platform-spi/supply_manual.py --fast-label` 第二段 19 / 19：下单 → 冷静期 1 分钟后交接 → 「人工采购单 · 待接单」→ 接单 → 录运单号 → 订单已发货、买家追踪含运单号（日志 `~/.cache/shop-spi/logs/s6-supply_manual-8e0cc20.log`）；②取消 / 改址演示（脚本 `~/.cache/shop-spi/tmp/S6/run/s6_demo.py`，复用 supply_manual 的数据准备）25 / 25：交接前改址 → 采购单收件邮编为新地址；人工接单后再改址 → `TRADE_ADDRESS_LOCKED`、地址版本不变；交接后买家取消 → 拦截 pending、售后停在 INTERCEPTING → 运营拒单（供应商侧取消）→ 供应链回报 → 退款关单、发货单 INTERCEPTED（日志 `s6-cancel-address-8e0cc20.log`）；③`scripts/demo/e2e/reverse_flows.py --fast-label` 46 / 46，与基线一致（`s6-reverse_flows-8e0cc20.log`）。dev 上没有留下未处理的直发单（改址那单已发货，取消那单已退款）。
  - **遗留**：①已交接后不支持部分取消（整单取消，#372）；②签收兜底只在供应商报告晚于出库 30 天时生效，扫描式兜底待 S8 / S9（#377；S8 已补，#398）；③直发包裹退回发件人（回到供应商）的回补与索赔待 S9（#382）；④发货单待办 `supplier_issue` 的页面展示与处理在 S8（已做，#397）；⑤直发退货入平台仓按移动均价估值，成本口径待 S7 会计答复。
- **S8 供应链管理后台**（2026-11-19，设计变更 platform-spi #390–#399，PR #108）：管理后台「供应链」组补齐采购单看板（八栏计数、三个积压指标、状态流水）、异常工单（含 S6 的发货单待办：交接失败可重新交接、其他标记已处理）、货源选品（目录搜索提示额度与缓存、自动校验六项、通过 / 驳回、生成 listing-md/v1 发品草稿提交到发品审核）、商品绑定（列表、停用）、供应商与连接（修改、启停、一键建虚拟仓、未占用连接下拉）、承运商映射、连接健康（近一小时调用量与失败率）；人工采购单页补库存录入与按行部分发货。权限拆为 `supply:read` / `supply:manage` / `supply:operate`：自营运营三项都有、财务只读、客服没有。S6 遗留：直发签收兜底扫描 `fulfillment.dropship-delivery-check`（过承诺送达 + 3 天无签收：供应商报告已签收则推进，否则进待办 DELIVERY_UNCONFIRMED）。#360 决定连接不共用，部署配置预登记 `manual-2`、`manual-3`。
  - **上线前配置**：无新开关（签收兜底随 `supply.handoff`）；可选 sys_config `supply.curation.min-stock`（默认 10）、`supply.curation.max-sla-days`（默认 5）、`fulfillment.dropship.delivery-confirm-days`（默认 3）。
  - **dev 走查（`e61c207`，2026-11-19）**：`scripts/demo/platform-spi/supply-admin-pages.py` 用三个预置角色的一次性员工各开 8 页（无头 Chromium），27 / 27 通过：自营运营菜单可见、页面正常、维护与操作按钮可见（看板显示 dev 上 S4 演示留下的人工采购单，收件人掩码）；财务只读页正常、维护按钮隐藏、人工采购单 403 页；客服看不到「供应链」菜单、直接访问 8 页全部 403 页。记录 `docs/demos/platform-spi/supply-admin-pages-e61c207.md`，截图在本机 `~/.cache/shop-spi/S8-walk/`。
  - **遗留**：①看板积压阈值为常量（30 分钟、2 小时），需要可调再进 sys_config；②连接健康的调用统计按接入包、本实例口径（运行时不按连接计）；③发品草稿的品牌、图片、卖点、合规由运营补全（AI 改写在 AI 泳道）；④停用绑定不会立即把虚拟仓可售清零（等下一次库存同步，S3 行为）。
- **S5 CJ 接入包**（2026-11-19，PR #109，设计变更 platform-spi #362–#369）：接入包 `plugins/shop-plugin-supply-cj`（包 `supply-cj`、提供方 `cj`、非关键；货源 TCK 25 过 0 跳过）与本地模拟服务 `deploy/docker/cj-mock`（dev 12116 / staging 22116）；supply 核心 S5-1：供应商订单 id 变化或原单被拆走时旧行置 `REPLACED`、采购单改查新 id；目录入库写变体尺寸与 HS 编码。部署配置：身份 `dropship.self.vsmall.2c` 的货源提供方 `[cj, manual]`，连接 `cj-main`（dev / staging 指向 cj-mock，prod.env 指向 CJ 正式地址与 `secret:prod/cj/api-key`、`open-id`）。开关沿用 `supply.*`（默认关），只有后台登记了 CJ 供应商与 `cj-main` 连接后才会调用 CJ。runbook `docs/runbook/cj-sandbox.md`；集成测试 `CjSupplierFlowIntegrationTest` 对 cj-mock 跑通（**对 cj-mock 通过**）。
  - **#368 已解决（S3c，见下条）**：核心下单前预询运费，预期总额含运费，缺省 `supply.po.max-overrun = 0.05` 下 CJ 采购单正常付款；集成测试与 dev 演示不再把该参数调到 5。
  - **dev 核对**：S5 合并（`e6f4426`）后在 `c8b6b61`（含 S3c）上跑 `supply_cj.py --fast-label` 全部通过（22 项），见 S3c 条目与 `docs/demos/platform-spi/supply-cj-c8b6b61.md`；承运商映射 USPS → USPS 经 S8 接口登记，买家侧已发货。
  - **待 CJ 沙箱账号到位后复演（用户待办）**：开通 CJ 沙箱账号 1 个（dev）、预发与生产各 1 个正式账号（每个 webhook 主题只能登记一个回调，预发账号每月需一笔小额交易防 `1600014` 停用）；复演步骤见 runbook，顺带实测 DISPUTE status 写法、ORDER 报文的 orderStatus 与订单 id 变化时是否带原 id、LOGISTIC 换运单号时是否带旧号、重复单号 `1603003` 的回显形态、`order/list` 能否按 orderNumber 查、缺货拦截的原因码。复演前只记「对 cj-mock 通过」。
  - **遗留**：①对账只按采购单的一个供应商订单号查，拆出的第二个子单只经 webhook 得知（#362）；②令牌桶是进程内的，web / worker 多副本各算一份，Redis 共享预算等统一计量卡 R7（#365）；③`supply_supplier_order.status` 现在可能是 `REPLACED`（不在 `SupplierOrderStatus` 枚举里），S8 / S9 读这一列不要直接 `valueOf`。
- **S3c 采购单运费预询价**（2026-11-20，PR #123，设计变更 platform-spi #348、#349，解决 #368）：提交循环在首次提交前对声明 `FREIGHT_QUOTE` 的提供方（CJ）预询运费，选最慢 ≤ 10 天里最便宜的方式并指定给下单；预期总额 = 货款 + 运费，上限 = 货款 ×1.05 + 运费上限（预询 + max(10%, 1 美元)）；付款前 CJ 待付款订单给出应付拆分，货款与运费分开判定，运费超容差开 PRICE_ABOVE_MAX（原因码 FREIGHT_ABOVE_MAX）不付款。人工供应商不支持预询价，行为不变。契约不升版本（`SupplierOrderView.cost` 语义细化 + 货源 TCK 新用例）。
  - **上线前配置**：可选 sys_config `supply.po.freight-overrun`（0.10）、`supply.po.freight-overrun-min`（1.00）、`supply.po.freight-max-days`（10）；部署配置 `CJ_LOGISTIC_NAME` 非空时 CJ 报价只返回该方式。
  - **dev 核对（`c8b6b61`，2026-11-20，总控执行，日志 `~/.cache/shop-spi/logs/supply_cj-c8b6b61.log`，记录 `docs/demos/platform-spi/supply-cj-c8b6b61.md`）**：`supply_cj.py --fast-label` 全部通过（22 项），`supply.po.max-overrun` 保持缺省 0.05：先预询运费（调用轨迹 QUOTE:OK），预期总额 = 货款 + 预询运费 = 10.48，可接受上限 11.79（运费上限 5.28），没有 PRICE_ABOVE_MAX 工单；采购单 cj ACCEPTED → SHIPPED，买家订单 SHIPPED 并显示运单号。**总控确认**：`SupplierOrderView.cost` 待付款时可给应付拆分属于语义细化，向后兼容，不升契约版本。
  - ~~请总控确认：契约语义细化~~ 总控已确认（见上条 dev 核对）。遗留：预询后、首次提交前改址不重新询价（付款前判定兜底）。
- **暂不处理（2026-11-17 用户决定：现阶段只在本机开发验证，验证通过后再买生产服务器与 IP）**：Cloudflare 的站点 A 记录（含 `go`）、SSL/TLS 设置、`www` 按 IP 限流（拟 120 次 / 10 秒，排除 `/_next/`）、源站证书，买服务器后按 `docs/runbook/domains.md` 第 5 节一次做齐；Bot Fight Mode 保持关闭（会拦截 `hooks` 回调）。Cloudflare 已可由总控经 MCP 操作（vsmall.cc 免费版，目前只有邮件记录）。防洪阈值在类生产压测后再定。本机用域名方式访问时 SwitchHosts 方案补上 `go.*` 主机名（`gen-local-certs.sh` 打印的 hosts 行已包含）。

**下一步**

- 波次 0、1、2 已完成（2026-11-18，验证见「一、最后验证结果 · 2026-11-18 波次 2 收尾」）。进行中：波次 3（S2、N1 等，见 `docs/plans/platform-spi-wave3.md`）、波次 5a（M5 支付后续、M4）。新卡 A8（其余约 35 个事件补 bizCode，platform-spi #66 的范围，低优先级，12/18 冻结前）。新包照 `plugins/CLAUDE.md`「如何新建一个包」，必须有一个继承 `PackageTck` 的 `*TckTest`。
- Flyway 版本号 2026-11-18 起全局领号（`~/.cache/shop-spi/claim-migration.sh`，platform-spi #91），主计划「编号段」表的 Flyway 列作废；S1-3（退货入仓避开虚拟仓）并入 S6。

**遗留 / 需总控决定**

- **设计快照与主文档的出入（已处理，2026-11-18，PR #77，platform-spi #94）**：①商品、Agent 发品与发品协议、搜索与导购、超时与定时任务四页已以主文档全文为底恢复正文，截断后仓库的改动全部保留，`全部文档合并.md` 已重新生成；②SPI 规范页整页比对后以仓库为准回写主文档；③评审页整改清单按总控决定以仓库为准（“计划任务 X”）回写主文档。遗留：这四页里仓库有、主文档没有的补充说明与任务行（商品页 2 处、Agent 页 #782 小节、超时页 #326 #327 两条与 #330 #331、cs.case-sla 等 6 行，清单见 PR #77）未回写主文档，待总控决定。
- 泳道 A：见上方泳道 A 条目（platform-spi #3、#5、#8、#10、#11）。
- 泳道 B：B2 缺省父优先、白名单比规范页宽（platform-spi #103，请确认；#106 已把 jakarta / javax 收窄）；#101 已处理（`6fc4dcf`，1.2.0 上消费端验证通过）。
- B3 的差异（platform-spi #104）：超时换线程后 `BmfCache`、MDC、事务等 ThreadLocal 在实现里不可见；并发上限只按业务包、没有按连接；熔断只留扩展口；`InvocationException` 到 `SpiException.Kind` 的映射在 R 泳道做。
- R1 的差异与给后续任务的提示（platform-spi #200–#212）：①提供方不经 bmf 执行器（契约不能继承 bmf `Spi`），业务扩展经它但实现类须继承 `BizExt`、回调须是调用处直接的 lambda、平台默认包须覆盖 `isSupport` 为真（R3）；②熔断名 `<code>[-分组][@非默认连接]`，第一次用到才注册 Gauge（M3–M5 改旧熔断名前不会撞名）；③`sys_config` 配置源、配置留痕与回滚、「每个可下单身份能解析出支付与履约」的校验、按 SPI / 按身份停用与灰度未做；④`secret:<路径>` 依赖部署脚本把密钥注入成 `SHOP_SECRET_*` 环境变量，R2 或上线前配置落实。
- B5 的差异（platform-spi #107）：`scriptEnabled` 缺省关闭是泳道 B 唯一改了 1.1 缺省行为的项；选择结果缓存做成开关（R1 打开）；`SpiSwitch`、`BmfCache`、`InternalSpiFactory` 绑定仍是进程级共享；基线文档里「B5 删除 EagleEye / Diamond」未做，留待后续。

**需要用户处理**

- 目前无（Cloudflare 与防洪阈值推迟到购买生产服务器后，见上「暂不处理」）。

## 平台 SPI 波次 4 的用户与外部待办（2026-11-19）

- 已决定：聚合发布服务 Ayrshare 主用、Zernio 备用（上线前两周试用对比）；AI 标准档改 Sonnet；发品协议也受「须另一人复核」开关约束；AI 动作与选品参数按推荐起步值。
- 待你处理：①律师：货源图片能否用于社媒（推荐默认只许站内）、AI 客服回复是否需标明 AI 生成（确认前一律人工批准后发出）；②会计：CJ 预充值按预付账款入账；③CJ 沙箱 1 个、正式账号 2 个（预发、生产）；④登录 CJ 政策页确认索赔时限（系统先按 30 天兜底提醒）；⑤申请 Meta、TikTok 开发者应用；⑥开通 Ayrshare（与 Zernio 试用）。
- 详见 `docs/plans/platform-spi-wave4.md` 开头「总控决定」。

## 一、最后验证结果

### 2026-11-18 波次 2 收尾（平台 SPI 运行时接入）

- **合并**：R1 `shop-spi-runtime`（PR #58）、R2 包的构建与镜像（#63）、R3 现有扩展点迁到新运行时（#69）、R4 场景包（#73）、R5 门禁与契约测试骨架（#64）、R6 后台「平台配置 → 扩展与接入」（#70，dev 页面走查记录 #74）。波次 2 全部完成。
- **四套演示**（`--fast-label`；结果与基线一致）：

| 脚本 | 结果 | 基线 | dev | 日志 |
| --- | --- | --- | --- | --- |
| gap_flows.py | 75 / 75 | 75 | bc600b4（R3）；f8bacce（R4）75 / 75 | `~/.cache/shop-spi/logs/r3-gap_flows-bc600b4.log`、`r4-gap_flows-f8bacce.log` |
| reverse_flows.py | 46 / 46 | 46 | bc600b4（R3）；f8bacce（R4）46 / 46 | `~/.cache/shop-spi/logs/r3-reverse_flows-bc600b4.log`、`r4-reverse_flows-f8bacce.log` |
| payment_flows.py | 54 / 54 | 54 | bc600b4（R3）；19ded4c（波次 2 收尾）54 / 54 | `~/.cache/shop-spi/logs/r3-payment_flows-bc600b4.log`、`w2-payment_flows-19ded4c.log` |
| oversell.py | 8 / 8 | 8 | bc600b4（R3）；19ded4c（波次 2 收尾）8 / 8 | `~/.cache/shop-spi/logs/r3-oversell-bc600b4.log`、`w2-oversell-19ded4c.log` |

- **部署与门禁互斥**：dev / staging 部署全程取本机门禁锁 `/tmp/shop-spi-gate.lock`（platform-spi #92，`docs/runbook/self-hosted-runner.md`「与本机门禁互斥」），此前 R5、S1、A7 的部署都因与门禁并行 OOM（exit 137）失败过。
- **门禁两种模式**（2026-11-18 用户批准，platform-spi #95、#96，PR 见 `chore/gate-speedup`）：`<基线>...HEAD` 的每个改动都在文档白名单内（`docs/**/*.md`、`docs/design/images/` 下的 png 与 jsx、其他位置的 `*.md` 与 `CLAUDE.md`，但不含 `frontend/`、`scripts/`、`.github/`、`.semgrep/`、`db/`、`deploy/` 下与路径带 `src/`、`resources/` 的；删除与重命名两端也须在白名单；空 diff 不算）时走「纯文档」：只跑 commitlint、table-owners、migrations、gitleaks、semgrep（扫描照跑，跳过规则自测），其余 9 道记「跳过（纯文档）」，summary.md 首行写「模式：纯文档」，几分钟出结果；其余为「全量」14 道。判定脚本 `scripts/ci/docs_only.py`，local-ci 与 merge-check 都用基线上的版本。
- **门禁测试提速**（2026-11-18，platform-spi #97–#99）：app 集成测试共享一个 MySQL（每上下文独立空库、tmpfs）与手动任务轮询间隔可配，同一基线实测 `./mvnw -B verify` 1577 → 1023 秒（约省 9 分钟）。2 fork 并行（#99）因压缩实测次数未测、未采纳。
- **测试容器共享**（2026-11-19，platform-spi #88、#89）：stripe-mock、Mailpit、easypost-mock、MinIO 改为每 JVM 一个共享容器（`SharedContainers`），遗留 3 处独立 MySQL 改 `SharedMySql`。同一基线全量 verify：测试容器峰值 40 → 12、VM `free` 最低 449 → 1181MB，墙钟 1191 / 1219 秒持平，699 个测试两次全过。未共享：paypal-mock、TaxEngine 的 stripe-mock、Redis（原因见 #88）。
- **门禁按改动范围分模式、轻量段移出锁**（2026-11-19 用户批准，platform-spi #80、#81，分支 `chore/gate-scoped-modes`）：除纯文档外新增「仅前端」（跳过 backend-verify、diff-coverage-backend）与「仅后端」（跳过 frontend、diff-coverage-frontend），改 OpenAPI 快照 / 后台菜单 / 政策页迁移 / 门禁脚本或前后端都改仍走全量（判定 `scripts/ci/change_scope.py`，见第五节）。`local-ci.sh --stage light|heavy` 分段，`~/.cache/shop-spi/run-gate.sh` 排队前先跑轻量 9 道、失败不排队，拿锁后只跑重的 5 道。按最近全量门禁各道耗时估算占锁：全量约 28 分钟、仅后端约 27 分钟、仅前端约 5 分钟（images 约 3.5 + frontend 约 1 分钟）。
- **主文档**：平台 SPI 计划期间 `docs/design/` 的改动（2026-11-16 起）已回写 Claude Docs 主文档（platform-spi #93），`docs/design/全部文档合并.md` 已重新生成。

### 2026-11-17 波次 1 收尾（平台 SPI 泳道 A 业务身份）

- **dev 版本**：A7（PR #60，合并 11c5eb9）随 dev 737d199 部署；worker 侧日志跟进（PR #66，platform-spi #67）随 1d48eed 部署。
- **日志带业务身份**（JSON 日志字段 `biz_code`）：在 1d48eed 上下单 S212283462267419033702（父单 P212283462254416691402），web 的 `pay order: parent=P212283462254416691402, orders=[S212283462267419033702], amount=18.59` 与事件监听（`OrderTaxReverseListener` 等）、worker 的 `label purchased: delivery=… order=S212283462267419033702 packages=1` 都带 `"biz_code":"self.vsmall.2c"`。737d199 上 web 侧已带；worker 侧缺记录（事件监听在 web 执行，worker 打单成功不打日志），由 PR #66 补齐后复验。
- **四套演示**（`--fast-label`；结果与基线一致）：

| 脚本 | 结果 | 基线 | dev | 日志 |
| --- | --- | --- | --- | --- |
| gap_flows.py | 75 / 75 | 75 | 737d199 | `~/.cache/shop-spi/logs/a7-gap_flows-737d199.log` |
| reverse_flows.py | 46 / 46 | 46 | 737d199 | `~/.cache/shop-spi/logs/a7-reverse_flows-737d199.log` |
| payment_flows.py | 54 / 54 | 54 | 737d199 | `~/.cache/shop-spi/logs/a7-payment_flows-737d199.log` |
| oversell.py | 8 / 8 | 8 | 1d48eed | `~/.cache/shop-spi/logs/a7-oversell-1d48eed.log` |

  oversell 与前三套（17:02–17:26 EST）间隔一小时（18:29 EST），未触发 OTP 限频。
- **A6 dev 结果**（总控提供）：dev 6d0002b 上业务号是订单号的凭证 1352 条 biz_code 空值 0；关联订单的工单 36 张空值 0（按 platform-spi #48 无法回填的非订单号旧凭证不计入）；`oversell.py` 8 / 8（`~/.cache/shop-spi/logs/a6-oversell-11171211.log`，约 12:15 EST）。
- **此前各任务的 dev 结果**见上方「平台 SPI 计划进度」泳道 A 条目（A4 payment 54 / 54、A5 reverse 46 / 46）。
- **总控已决定（2026-11-18）**：platform-spi #66 列出的约 35 个事件补 bizCode，立为 A8（低优先级，12/18 冻结前，platform-spi #90）。


### 2026-11-12 全量 E2E 与修复（最新）

记录 `docs/uat/full-e2e-4a83d6b.md`。一期 7 条核心闭环的成功与逆向路径全部跑通，发现的 E5–E32 由 PR #14–#25 修复（设计变更 5-#710–#764），复核中另修 #762–#764。最终在 dev `957a338` / `63759a3` 上：`gap_flows.py` 75 / 75、`reverse_flows.py` 46 / 46、`payment_flows.py` 54 / 54、`oversell.py` 8 / 8；买家站售后历史与后台 11 个页面（Playwright）复看通过。dev 上 E18 遗留的 3 笔退款失败测试单已线下退款并双人复核，库存对账 OPEN 差异 0。仍待外部条件：Turnstile（E22）、Stripe 测试 key（信用卡场景）。

### 2026-11-14 零元单、卡最低金额与后台文案（PR #33–#37）

- **零元单（5-#781、#783）**：应付为 0（如客服补偿券抵扣全部商品且免运费）时不走支付渠道，支付内部记“无需支付”后直接待发货，不弹二次确认；结算页 “No payment needed” + “Place order”，订单 / 收据显示 “No payment needed”，取消后不显示 Refunded / Paid、行上写 “1 canceled”。券只抵商品（与 Amazon、eBay 一致；能抵运费与税的是余额 / 礼品卡类付款方式，二期）。每账号每业务日零元单上限 `trade.zero-pay.daily-limit`（默认 3）。dev `5ff4bbb` / `c578428` 上用补偿券 + 运费券走通下单、发货前取消（原券返还）与页面文案。
- **银行卡最低 $0.50（5-#782）**：应付 $0.01–$0.49 时只给 PayPal 并提示；服务端拒绝该区间的卡支付。后台设价低于 $0.50 照常生效并给不拦截提示（批量预览同样）；Agent 发品协议不含价格，不加校验。dev `cfd4bf0` 上验证中文设价提示与 $0.30 结算页。
- **后台文案（5-#777–#780）**：部署后用运营账号页面发品复验通过；产品审核须另一人做成开关（默认关，上线前打开）；商品上架原因、产品保存提示、批量上下架失败原因与网关 502 / 断网兜底提示按请求语言出中文。
- **补测（5-#784）**：游客购物车合并保留买家参数（attr_key 参与行身份）的集成测试。

### 2026-11-14 按预置角色走查与跟进

dev `5eeb39a` 上用 9 个预置角色（10 个一次性账号）在 Chrome 走了菜单、页面、主要写操作与越权，后端鉴权无越权放行（记录 `docs/uat/role-walk-2026-11-14.md`，开发自查，不替代 UAT）。发现的 R1–R5 与需决定的 D1–D6 按用户决定处理（5-#770–#776）：隐私请求内部备注不再发给买家、无权页面显示 403、验收时间线不重复、代客创建选商品行、侵权通知主题计数；运营补订单与运费权限、经营指标单独授权、待办按业务领域分组、后台错误提示中文、新增技师与风控预置角色；低于成本改价的审批改为上线前配置（三节）。

### 2026-11-13 dev 补验证

在 dev `10eb3b8` 上补了此前只走集成测试或未测的几项（5-#766）：#430 时段占满的结算页、TRACKING_NOT_ACTIVATED 与 PACKAGE_LOST_CHOICE 真实发送（Mailpit）、WebKit（桌面 Safari 与 iPhone 14）跑买家主路径。顺带发现并修复两处缺陷：CSP 违规上报被 CSRF 拒绝、指标恒为 0（5-#765）；列表卡一键加购的读屏名称不含可见文字（WCAG 2.5.3，5-#767）。

### 2026-11-13 handoff 内部项收尾

按 handoff 逐项核对后，内部可做的两项已完成（5-#768、#769）：#522 推荐的政策页回退告警（Loki 日志告警，staging 上验证了日志可达与查询，实际触发待下次发布）；dev 遗留的 143 个测试服务方（会遮住新建服务方的时段）停用 135、保留 5 个名下有未完成工单的，并修了 e2e 收尾不停用服务方的根因。其余待办都依赖你的决定或外部条件（见三、四节与附录）。

### 2026-11-10 全量功能验证

> 全量功能验证在 dev `81ef18d`（新 #1 合并后）上做，2026-11-10，记录见 `~/.cache/shop-verify/verify-81ef18d.md`。只发现一个功能缺陷 D1，由新 #2 修复；修复后在 `572f3ea` 上复验。

| 项目 | 结果 |
| --- | --- |
| 验证基线 | 全量：dev `81ef18d`；复验：dev `572f3ea`（新 #2 合并后）与 `c7b5fb5`（新 #4 合并后） |
| dev / staging 版本 | 都是 `c7b5fb5` |
| dev 运行状况（`81ef18d` 验证期间） | web、worker 重启 0 次，OOMKilled false。内存 web 1.046GiB、worker 1012MiB，上限 1.125GiB，余量小（见三节运维待办） |
| 演示（`81ef18d`） | 全链路 70、服务券 17、评价 47、召回 36、投诉 34、PayPal 22（只对本地模拟服务）、买家资产 22、搜索运营 20、后台页面 17、发品 B/C/D 5、标签规则 SLA 41、邮件模板 97，全部通过。以下几项原脚本中止，用包装脚本或手工补验后通过：送装 A–D（19 + 13 + 13）、偏好与退订 5 步、FTC 40、小功能 23、剩余功能 38/39（唯一失败是 D1）。包装只改时序、响应解析或时段选择，不改断言。中止原因都是脚本问题，已由新 #2 修复（5-#593–#599） |
| Playwright（`81ef18d`，dev 真实后端） | 桌面 87/88：唯一失败“技能包暂存”是用例问题（1.6.0 已发布，后端按设计拒绝），已改用例（5-#596）。手机 47/47 |
| 其他核对（`81ef18d`） | 政策页 7 页与进 CMS 前逐字一致；买家站 630 条英文无变化、`lang=en-US`；后台 14 页无未翻译 key；搜索 ext_tags 打标 → 重建 → 按标签筛到 → 撤标，通过 |
| 功能缺陷 D1 | CMS 发布后买家站缓存失效从未成功，只能等 60 秒 TTL（JDK HttpClient 默认发 h2c 升级，Next.js 直接断连）。新 #2 改为 HTTP/1.1（5-#590），同类客户端一并改（5-#591） |
| `572f3ea` 复验 | `remaining.py` 37/37，含“买家站 5 秒内看到第 2 版”（D1 已修复）；`small-functions.py` 通过 |
| 复验（补齐） | `572f3ea`：ftc-delay 40/40（长等待后自动重登录生效）。install 场景 B 原脚本仍失败：买家时段按“日期 + 窗口”合并、同键按服务方优先级只取一家，dev 上历次演示留下的 138 个服务方遮住了本次服务方 → 新 #4 改为优先级 1、结束后停用（5-#600），用新脚本 13/13。`c7b5fb5`：walk-admin-write 22/22（技能包用例暴露后台缺陷 5-#605，已修） |
| 新 #4 修复的缺陷 | ① 告警注解模板：9 条规则 28 处 `$$labels` 在 Grafana 13 下展开失败（5-#601），校验拦截（#602）；② 后台 22 处 mutation 回调返回 antd message 的 thenable，提示消失前按钮转圈、弹窗关不掉（#605）；③ 测试端口冲突：Tomcat 绑 0.0.0.0 时随机端口可能与 Colima 转发的容器端口重叠，localhost 请求被转发到容器，导致 ListingProtocol 偶发 404 / 403；测试 profile 绑 127.0.0.1（#606） |
| 告警可达 | 2026-11-10 staging 演练通过：OpenSearch 停 4 分钟，firing 邮件 13:08、resolved 邮件 13:13，你已确认收到。熔断、通知发送失败、任务逐条失败等规则仍未实际触发 |
| staging | 已部署 `c7b5fb5`，合成流量（`572f3ea`）通过。连续零差异（四项口径：钱货巡检、金额巡检、税务补算、事件未完成；不含库存对账）：2026-11-02 至 11-09 **连续 8 天**，“连续 5 天零差异”已达成（staging 口径，生产仍需重新计） |
| 仍未真实验证 | 第二种语言的端到端（只有单测）；PayPal 与 Stripe Tax 客户端改 HTTP/1.1 只对模拟服务验证（5-#597：PayPal 客户端 11-12 在 dev 对 paypal-mock 跑通 `payment_flows.py` 54 / 54；dev 默认关闭 `tax.stripe`，Stripe Tax 客户端只经门禁集成测试），真实服务端待 key；邮件模板 PAYMENT_ACTION_REQUIRED 只走集成测试（TRACKING_NOT_ACTIVATED、PACKAGE_LOST_CHOICE 与 #430 时段占满已于 2026-11-13 在 dev 补验，5-#766）；真机（WebKit 已在 dev 跑过，5-#766）；真实 Stripe、PayPal、SES |
| 技能包发布 | dev 上走通发布与双人复核（场景 A，13 项通过）。此后 dev 由快照下发，以后升版本要暂存并由第二人复核才生效 |

## 二、一期状态

| 范围 | 状态 |
| --- | --- |
| 迭代 0–4：工程底座、商品浏览、交易支付、履约逆向、上线加固 | 编码完成 |
| 迭代 5：服务券与电子凭证、评价、发品 MCP、召回、投诉举报、PayPal（只对本地模拟服务验证）、COGS 与库存账务 | 完成（旧 #104–#110） |
| 迭代 6：送装与安装、通知偏好与退订、弃购邮件（默认关闭）、FTC 二次延迟 | 完成（旧 #112–#116） |
| 未排期能力：买家资产、搜索运营、帮助中心、模板与映射、任务大盘、价格治理、税务配置、技能包发布 | 完成（旧 #117–#122） |
| 验收与收尾：标签与扩展属性、规则库与巡检、工单时限与自动分派、SMTP 重投、Redis 不再是启动强依赖、必选属性补选 | 完成（旧 #123–#131） |
| 切片 N 非功能收尾：渠道熔断、同步发送重投、监听器并发上限、告警规则校验 | 完成（旧 #135，5-#450–#457） |
| 切片 F2：延后的小功能、通用扩展点框架 | 完成（旧 #141，5-#480–#504） |
| 切片 G 剩余功能：政策页进 CMS、发布即失效、POLICY_UPDATE 分批、映射过滤条件、模板多语言、发送日志查询、同意层配置、任务大盘处理量与重放、税务表格与税码映射、MSRP 依据文件、游客工单系统内回复、审计留存 | 完成（旧 #142，5-#520–#559） |
| 切片 H 前端多语言：buyer-web next-intl、admin-web react-i18next | 完成（新 #1，5-#560–#588） |
| 验证修复：D1，演示与 E2E 脚本 | 完成（新 #2，5-#590–#599） |

**明确推后（有理由，不算遗漏）**：

| 项目 | 理由 | 变更 |
| --- | --- | --- |
| 短信（Twilio）、第三方服务商开放 API | 依赖外部账号 | — |
| Stripe Tax 日对账 | 依赖真实账号 | 5-#557 |
| 购物车级、子单级参数仍走 FieldWhitelist | 不在一期收尾范围（游客合并 attr_key 的测试已于 2026-11-15 补上，5-#784） | 5-#504 |
| 客服队列积压告警 | 非功能，你说先记录 | 5-#493 |
| 交易展示标签追加码 | 等你确认（见附录 D） | 5-#585 |

此前推后、现已完成：通用扩展点框架（5-#360 → #500）、搜索 extTags 等接线（5-#361 → #480、#488、#503）、WELCOME 等 4 封邮件（5-#347 → #484–#487）、工单高峰档与坐席在线分派（5-#363、#365 → #491–#493）、政策页进 CMS（5-#244 → #520）、前端多语言（4-#237 → #560）。

设计变更 iteration-5 #450–#599 已回写 `docs/design/` 与主文档（各页“一期收尾（2026-11-10）”小节，与上文冲突时以该小节为准）。只有附录列的事项等你确认。

## 三、用户待办（按优先级）

| 优先级 | 事项 | 怎么做 / 解锁什么 |
| --- | --- | --- |
| P0 | **GitHub Actions** | 仓库已迁 voyageseekllc。确认公司账号的托管分钟数（见运维待办）后在 main 重跑 CI，首跑 e2e-nightly 与 Lighthouse。旧仓库的 Actions 升级 PR（旧 #2 #5 #8 #9 #11）要在新仓库重新评估。停摆期间一直用本地门禁替代 |
| P0 | **Stripe 测试 key** | 真实复演、日对账、3DS 回归、Stripe Tax 核对。步骤 `docs/runbook/stripe-test-mode.md` |
| P0 | **生产目标与 live 密钥**（Stripe、EasyPost、SES） | 压测、数据初始化、生产冒烟都依赖它。建议首发单台 Docker 主机 + 托管 MySQL / Redis。`docs/runbook/prod-docker.md`、`data-init.md` |
| P0 | **律师审阅**（含 DMCA 指定代理人登记） | 清单 `docs/legal/review-checklist.md`，事项见附录 A 与 D1。代理人须在美国版权局登记后才有避风港保护，登记后在后台 CMS 改政策页（政策页已进 CMS） |
| P0 | **VS Mall 改版图片授权**（2026-11-11 新增） | 买家站首屏 `frontend/buyer-web/public/brand/home.webp`、服饰故事区 `apparel.webp`，以及 dev 演示数据的 12 张商品图，均取自官网 voyageseekllc.com，官网自注“Representative photo of a similar item”（同类商品示意图）。**正式上线前确认授权或换成实拍图**（后台商品编辑换图；品牌图替换 `public/brand/` 后重新构建买家站镜像） |
| P0 | **配送政策第 2 版律师审阅**（2026-11-11 新增） | 已按官网口径发布（迁移 V202612226603：$5.95 / 满 $75 免运费 / 加急 $14.95 / 1–3 个工作日发出 / 30 天退货），未群发政策变更通知。与上面的律师审阅一并进行，确认按非重大变更处理是否可以（附录 D4 #664 / #679） |
| P0 | **平台域名切换到 vsmall.cc**（2026-11-14 新增，变更 5-#786） | 代码与文档的基础域名已改为 vsmall.cc，**下次部署前**须完成：Cloudflare 建 `@`、`www`、`admin`、`open`、`hooks`、`static`、`media` 记录并放源站证书（`docs/runbook/domains.md` 第 5 节）；SES 验证发件域 vsmall.cc（SPF / DKIM / DMARC），否则 system@vsmall.cc 发不出邮件；本机按新域名重新生成自签证书，更新 `~/.config/yuanyuan/staging.secrets` 的 `GATEWAY_TLS_DIR` 与 /etc/hosts。告警、客服邮箱仍是 @voyageseekllc.com，是否迁到 @vsmall.cc 由你决定 |
| P1 | **支付后台商家显示名改为 VS Mall**（2026-11-11 新增） | 需你在第三方后台操作：PayPal 的品牌名（部署环境变量 `PAYPAL_BRAND_NAME`，结算弹窗与买家对账单显示）、Stripe Dashboard 的 Public business name 与 Statement descriptor（买家信用卡账单显示）。改名后买家才不会在账单上看到旧名称 |
| P1 | **财务** | ① 已登记州 `tax.registered-states` **上线前必填**（为空时备用税率对所有州照算）；② 期初库存，须先于第一笔采购入库；③ 应付采购款科目与供应商付款分录；④ COGS 口径；⑤ 邮编前缀备用税率表（5-#538）；⑥ 审计留存分类（5-#547，与律师一起）。事项见附录 B 与 D2 |
| P1 | **EasyPost 测试 key** | 复演面单与轨迹，核实退回原因的真实取值。`docs/runbook/easypost-test-mode.md` |
| P1 | **PayPal 沙箱凭证** | 目前只对模拟服务验证。核实 #117 六项，含 INQUIRY 是否冻结资金。`docs/runbook/paypal-test-mode.md` |
| P1 | **UAT**（运营、客服、财务各一人） | 剧本 `docs/uat/`，在 staging 上约各半天。客服须知道：**工单只分给在线坐席**，没人开着后台就不自动分派（5-#492） |
| P1 | **上线前后台配置：改价与发品审核分离**（2026-11-14 新增，5-#776、#778） | ① “价格管理 / 护栏设置”打开全局“触发需审批”：低于成本、单次降价超过 30% 等改价进入待审批，由另一名有价格权限的员工通过后生效；② “参数与功能开关”把 `product.review.require-different-reviewer` 改为 true：员工提交的新产品与修改建议须由另一名员工审核通过。两项现默认关闭（本人确认 / 本人审核即可），主流自营零售上线后都要求另一人审批；③ 零元单每账号每业务日上限 `trade.zero-pay.daily-limit` 默认 3（5-#781），按运营需要调整 |
| P1 | **上线前配置：支付接入包**（2026-11-17 新增，平台 SPI 计划 M5，platform-spi #840–#855） | ①功能开关 `spi.cutover.payment` 生产取值 **1**（走接入包，迁移已预置）；出现支付异常先切回 0 再排查（`docs/runbook/incidents.md`「支付切回旧实现」），MC 删除旧实现后开关作废。②环境变量 `STRIPE_ENVIRONMENT=LIVE`、`PAYPAL_CONNECTION_ENVIRONMENT=LIVE`（连接的环境标记，缺省 SANDBOX；不影响请求地址）。③随支付正式账号开通，在 Stripe Dashboard 与 PayPal Developer 后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/payment/stripe/stripe-vsmall`、`…/payment/paypal/paypal-vsmall`；旧地址 `/webhooks/stripe`、`/webhooks/paypal` 保留为别名、不删（W5-9）。④密钥仍是原来的 `STRIPE_API_KEY`、`STRIPE_WEBHOOK_SECRET`、`PAYPAL_CLIENT_ID`、`PAYPAL_CLIENT_SECRET`、`PAYPAL_WEBHOOK_ID`，连接直接读它们，不需要新增 secrets |
| P1 | **上线前配置：物流接入包**（2026-11-18 新增，平台 SPI 计划 M3，platform-spi #870–#879、#890） | ①环境变量 `EASYPOST_ENVIRONMENT=LIVE`（连接 `easypost-main` 的环境标记，缺省 SANDBOX；不影响请求地址）。②随 EasyPost 正式账号开通，在 EasyPost 后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/logistics/easypost/easypost-main`；旧地址 `/webhooks/logistics/easypost` 保留为别名、不删（W5-9）。③密钥仍是原来的 `EASYPOST_API_KEY`、`EASYPOST_WEBHOOK_SECRET`，连接直接读它们，不需要新增 secrets；生产 `ADDRESS_VERIFIER=easypost`（prod.env 已是）时地址校验经接入包 |
| P2 | **上线前配置：客服工具 webhook 地址**（2026-11-18 新增，平台 SPI 计划 M2，platform-spi #885） | 选定 Gorgias / Zendesk 并接入后，在工具后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/support/<code>/<连接 id>`（一期桩为 `…/webhooks/support/stub/support-stub`）；旧地址 `/webhooks/support/{provider}` 保留为别名、不删（W5-9）。密钥仍是 `SUPPORT_TOOL_STUB_SECRET`，连接直接读它，不需要新增 secrets |
| P1 | **Claude API 预算与 key**（2026-11-18 新增，N1，platform-spi #511、#512） | ①确认 AI 月预算（sys_config `agent.ai.monthly-budget-usd`，起步 200 美元）、模型（重任务 claude-opus-5-5、轻任务 claude-haiku-5-5）与单价表；②在 Anthropic Console 建 key 并设 workspace 月度花费上限，key 放仓库外 secrets 文件 `SHOP_SECRET_<环境>_ANTHROPIC_API_KEY`；③dev 复演后再在生产打开开关 `agent.ai`（默认关闭，关闭时 AI 调用一律返回 AGT_AI_DISABLED）。步骤 `docs/runbook/claude-api.md` |
| P1 | **上线前配置：流量分析开关**（2026-11-17 新增，K1，platform-spi #400–#414；K3 补 #428） | “参数与功能开关”：①`analytics.shortlink`（短链点击计数）、`analytics.attribution`（订单归因）上线即可打开，只写自己库里的统计、不涉及第三方；②`analytics.touchpoint`（落地触点与 `yy_aid` Cookie）**律师确认“第一方触点按退出制”并补好隐私政策披露后**再打开，之前保持关闭（关闭时买家站不下发该 Cookie，订单不带匿名 id，归因全部记为 direct）。短链跳转不受开关影响；③`analytics.survey`（支付成功页自报来源问卷，K3）上线即可打开，不涉及第三方 |
| P1 | **上线前配置：PostHog 漏斗事件**（2026-11-19 新增，K2，platform-spi #429–#439） | ①PostHog 项目（美国区）开通、在 Billing 设费用上限；secrets 文件放 `SHOP_SECRET_PROD_POSTHOG_PROJECT_KEY`、`SHOP_SECRET_PROD_POSTHOG_PERSONAL_KEY`（只读个人 key，漏斗查询用），prod.env 设 `POSTHOG_PROJECT_ID`、`POSTHOG_BROWSER_KEY`（公开项目 key）；②**律师确认隐私政策披露 PostHog 后**再在「参数与功能开关」打开 `analytics.posthog`（服务端事件与后台漏斗）、`analytics.posthog.browser`（买家站浏览事件），之前保持关闭；`analytics.posthog.replay` 不开（一期不做会话回放）；③打开后按 `docs/runbook/posthog.md`「复演」核对一次 |
| P1 | **上线前配置：素材库与内容红线**（2026-11-19 新增，G1，platform-spi #700–#709） | “参数与功能开关”：①`agent.assets` 打开（关着时素材照常登记，但帖子不能引用任何素材）；②`agent.content-guard` 打开（关着时只查违禁词与功效宣称）；G2 帖子上线前两项必须为 1。③律师确认供应商图片社媒授权前保持 `agent.asset.supplier-default-license` = `["SITE"]`，逐家放开用 `agent.asset.supplier-license.<供应商 id>`（律师待办 G1-2） |
| P1 | **上线前配置：社媒自动发布**（2026-11-20 新增，G3，platform-spi #740–#753） | ①开通 Ayrshare（主用）、Zernio（备用），API key 写进仓库外的 secrets 文件（`SHOP_SECRET_PROD_PUBLISH_AYRSHARE_API_KEY`、`SHOP_SECRET_PROD_PUBLISH_ZERNIO_API_KEY`），生产 env 设 `AYRSHARE_API_KEY_REF` / `ZERNIO_API_KEY_REF` 为 `secret:prod/publish/<服务>/api-key`、`ZERNIO_PROFILE_ID`；②各社媒账号在两家授权，后台「授权管理」同步为已授权；③“参数与功能开关”打开 `growth.publish`，按平台逐个打开 `growth.publish.<平台>`；④复演清单见上方 G3 条目 |
| P1 | **上线后：Google Merchant Center 商品 feed**（2026-11-18 新增，K4，platform-spi #440–#447） | ①在 Merchant Center 登记 feed 地址 `https://www.{基础域名}/feeds/google-merchant.xml`（定期抓取，每天），同时在“参数与功能开关”打开 `search.merchant-feed`（关闭时该地址 404）；②Merchant Center 账号级配置运费与退货（feed 不带运费）；③验证并声明网站；④首次抓取后看诊断页错误与警告，有问题交开发修正。店铺品牌缺省 `vsmall`（`search.merchant-feed.store-brand`），品牌名定了再改。 |
| P1 | **上线前后台配置：改价与发品审核分离**（2026-11-14 新增，5-#776、#778） | ① “价格管理 / 护栏设置”打开全局“触发需审批”：低于成本、单次降价超过 30% 等改价进入待审批，由另一名有价格权限的员工通过后生效；② “参数与功能开关”把 `product.review.require-different-reviewer` 改为 true：员工提交的新产品与修改建议须由另一名员工审核通过。两项现默认关闭（本人确认 / 本人审核即可），主流自营零售上线后都要求另一人审批；③ 零元单每账号每业务日上限 `trade.zero-pay.daily-limit` 默认 3（5-#781），按运营需要调整；④ 供应商直发上线时打开 `inventory.supplier-warehouse`（供应商虚拟仓，platform-spi #300），按需调 `inventory.supplier.safety-default` / `safety-ratio` |
| P1 | **员工账号按新预置角色分配**（2026-11-14 新增，5-#771、#772、#775） | 自营运营已含订单查询 / 操作与运费模板；经营指标只给运营与财务；新增“技师”（id 30）“风控”（id 31）。建员工时按岗位选角色，员工账号与角色只由管理员维护 |
| P0 | **员工登录接入 Passport：切换前置**（2026-11-15 新增，5-#785） | 代码默认 `LOCAL`，不影响现有员工。切到 `PASSPORT` 前须由你：① 把 Claude Docs 主文档同步设计变更 5-#785（`docs/design-changes/iteration-5.md`，`docs/design/` 已回写）；② 部署顺序：Passport 的 `feat/app-rbac` 分支（**含单成员接口** `GET /api/service/apps/{appKey}/members/{sub}`）必须先于 shopping 的 `PASSPORT` 模式部署，否则安全事件全部失败，只剩 15 分钟对账兜底；③ 生产 Passport 客户端 `shopping-admin` 登记与密钥 `PASSPORT_CLIENT_SECRET` 存入 `~/.config/yuanyuan/prod.secrets`（只在创建响应出现一次）；④ 确定 1 到 2 个应急账号人选与保管人（`break_glass` 只能运维 SQL 设置，见 runbook“应急账号”）；⑤ 批准 staging 演练（需部署到 staging，runbook 第 9 节清单，记录模板 `docs/uat/passport-staff-login-2026-11-15.md` 待执行）；⑥ 迁移名单决定（`--dry-run` 后的重合账号处理）。步骤全文 `docs/runbook/passport-staff-login.md` |
| P1 | **压测环境** | 目标 600 次 / 秒、下单 10 单 / 秒持续 30 分钟。与生产主机同规格临时起一套 |
| P2 | **SES** 生产额度与退信、投诉回调 | 放量前从当前 SMTP 切过去。`docs/runbook/domains.md` 第 8 节 |
| P2 | **Turnstile** 生产 site key | 已接好、默认关闭。建议上线即开，风控升级为挑战需要它 |
| P2 | **旧仓库处理** | yangdy-buji/shopping 保留只读（remote `github-old`），是否归档或删除由你决定 |
| P2 | **Spotlight 排除仓库目录** | 系统设置里排除 `/Users/admin/works/shopping`，构建期间索引占 CPU 与磁盘 |
| P2 | **Colima 容量** | 16GB 主机给 12GB，再加会挤压宿主。2026-11-14 Colima 意外停机重启后配置变成 8GB（dev 后端重启、门禁超时），2026-11-15 已改回 12GB（重启前协调了同机其他会话，zc-db 需手动启动，Testcontainers 残留不恢复）。跑门禁时先停 staging，或换机器 |
| P3 | 值班名单与 P1 电话通道、GA4 ID、MinIO 异地备份、银行对账单来源、第三方渗透与无障碍审计、首批类目与运费模板 | 上线前后按需。告警目前只发邮件（可达已实测），建议接 PagerDuty 或 Opsgenie 免费档 |

其他提醒：Google Drive 的 `vsllc/mailbox.md` 存有 SMTP 凭据，建议删除或限制访问；生产密钥迁到生产主机后删除本机 `~/.config/yuanyuan/prod.secrets`。

### 运维待办（2026-11-10 新增）

| 事项 | 现状 | 建议 |
| --- | --- | --- |
| **Docker 磁盘** | 2026-11-13 复核：Docker 数据盘 40GB 用 27GB（71%）；卷可回收只剩 116MB（原 6.5GB 匿名卷已不在），未用镜像约 9GB 可回收 | 门禁前保持在 85% 以下；需要时 `docker image prune` 清未用镜像（先确认不是 staging 回滚要用的版本） |
| **web / worker 内存余量偏小** | `81ef18d` 验证期间 web 1.046GiB、worker 1012MiB，上限 1.125GiB；没有 OOM | 压测前用 NativeMemoryTracking 复核，必要时 dev / staging 上调到 1.5GiB |
| **GitHub 迁移** | 已迁到 voyageseekllc/shopping；旧仓库 yangdy-buji/shopping 保留只读 | 归档或删除由你决定（见三节 P2） |
| **公司账号 Actions 托管分钟数** | 私有仓库按分钟计费，nightly E2E 与 Lighthouse 用量较大 | 确认套餐额度；不够时 nightly 改为每周，或继续用本机自托管 runner |
| **dev 管理员凭据** | 2026-11-13 已轮换：密码改为随机 32 位，只写在 `~/.config/yuanyuan/dev.secrets` 的 `BOOTSTRAP_ADMIN_PASSWORD`（权限 600），新密码 + TOTP 登录已验证；TOTP 种子 `~/.config/yuanyuan/dev-admin-totp` | 已完成。staging 的管理员密码是另一套（`staging.secrets`），用户 2026-11-15 决定不轮换 |

### 已完成（原待办，2026-11-13）

| 事项 | 结果 | 剩余 |
| --- | --- | --- |
| 轮换 dev 管理员密码（原 P0） | 2026-11-13 经后台“修改自己的密码”接口轮换（随机 32 位），`dev.secrets` 同步；新密码 + TOTP 全新登录 LOGGED_IN。引导密码只在没有管理员时建号，部署不会覆盖 | 无 |

### 已完成（原待办，2026-11-10）

| 事项 | 结果 | 剩余 |
| --- | --- | --- |
| 渠道熔断 | 旧 #135（5-#450–#452、#457），桩与模拟服务上测过打开、半开、结果未知 | 熔断告警未实际触发（staging 注入故障时一并验） |
| 同步邮件重投 | 旧 #135（5-#453），验证码保持只试一次 | 载荷保留口径待确认（附录 D1） |
| 监听器并发上限 | 旧 #135（5-#454），连接池的一半 | 上限是否合适要压测确认（见四节） |
| 延后的小功能 | 旧 #141（5-#480–#493）：搜索按标签、WELCOME 等 4 封邮件、规则打标与巡检增量、坐席在线与技能、高峰档 | — |
| 通用扩展点框架 | 旧 #141（5-#500–#503） | 新扩展点没有生产规则（附录 D3） |
| 一期剩余功能 | 旧 #142（5-#520–#559） | Stripe Tax 日对账依赖真实账号 |
| 前端多语言 | 新 #1（5-#560–#588），英文逐字不变 | 第二种语言的 URL 与政策多语言待定（附录 D3） |
| 告警可达实测 | 2026-11-10 staging 演练，firing 13:08 / resolved 13:13 邮件你已收到 | 其余规则的实际触发（见四节） |

## 四、非功能待办（你说先记录，暂不做）

| 事项 | 现状 | 何时做 |
| --- | --- | --- |
| **熔断告警实际触发** | 熔断已实现（5-#450），告警 shop-channel-breaker-payment / degraded 未真实触发 | staging 由协调人注入故障 |
| **prod JVM 压测复核** | 堆 55%，最坏约 1.9GB，上限 2048MB。用 NativeMemoryTracking 复核。dev / staging 的 1152MB 同样偏紧（#301） | 压测时 |
| **监听器并发上限复核** | 已加上限（5-#454），压测时看 `shop_event_listener_waiting` 与事件最老年龄，确认上限合适 | 压测时 |
| **其余告警规则实际触发** | 告警可达已实测（OpenSearch 停机）。通知发送失败、任务逐条失败、OpenSearch 磁盘与写入块、熔断仍未真实触发。告警注解模板已修正（5-#601，新 #4），staging 部署后 grafana.log 无模板展开错误 | 生产主机就绪后 |
| **发布技能包并复核公网地址** | 校验和对应暂存时写死的地址，**发布前按实际地址重新暂存**。没有发布记录时退回运行时生成（#271、#272） | 上线前 |
| **打开日对账** | `payment.reconcile` 默认关（4-#368） | 拿到 key 后 |
| **PAYMENT_ACTION_REQUIRED 真实复跑** | stripe-mock 走不到，只经集成测试（#396） | 拿到 Stripe key 后 |
| **真实 SES 的 DKIM 与一键退订** | 只对 Mailpit 验证过 | SES 就绪后 |
| **真机** | WebKit 已于 2026-11-13 在 dev 跑过（桌面 Desktop Safari、手机 iPhone 14，5-#766；跑法 `E2E_WEBKIT=1 … --project desktop-webkit`，手机视口 `E2E_MOBILE_BROWSER=webkit … --project mobile`），真机未测 | UAT 时 |
| **前端性能观察** | 多语言后本机 Lighthouse 结算页 0.97 → 0.94、搜索 0.97 → 0.95（单样本，未确认是否真实退化，5-#573） | nightly Lighthouse 恢复后 |

## 五、约定

- **门禁跑法**：`bash scripts/ci/local-ci.sh <worktree 绝对路径> github/main`，合并前 `bash scripts/ci/merge-check.sh <worktree>`（基线缺省 github/main）。summary.md 首行写模式，四种模式按 `github/main...HEAD` 的改动自动判定，判定脚本一律取基线上的版本（改判定脚本或 `scripts/ci/` 的 PR 自身只能走全量）：**纯文档**（platform-spi #95、#96）——每个改动（含删除、重命名的两端）都在文档白名单内（`docs/` 下的 `*.md`，`docs/design/images/` 下的 png 与 jsx；其他位置的 `*.md` / `CLAUDE.md`，但不含 `frontend/`、`scripts/`、`.github/`、`.semgrep/`、`db/`、`deploy/` 下与路径中带 `src/`、`resources/` 的；空 diff 按全量），只跑 commitlint、table-owners、migrations、gitleaks、semgrep 5 道，其余 9 道记「跳过（纯文档）」；**仅前端**（platform-spi #80，`scripts/ci/change_scope.py`）——除文档外只改 `frontend/`，跳过 backend-verify、diff-coverage-backend（记「跳过（仅前端）」），images 照跑；**仅后端**——除文档外不改 `frontend/`，跳过 frontend、diff-coverage-frontend（记「跳过（仅后端）」）；以下文件算“两端”，改了一律全量：后端测试读的前端文件（`frontend/api-client/openapi/**` OpenAPI 快照——改了对外接口必改快照，所以改接口必走全量；`frontend/admin-web/src/menu.tsx`）、前端测试读的后端文件（`db/migration/` 下文件名含 `policy` 的政策页迁移）、门禁自身（`scripts/ci/**`、`scripts/diff-coverage.sh`）；前后端都改也是全量；**全量**——14 道。merge-check 按首行模式核对：执行的道全「通过」、跳过的恰好是该模式那组、失败 0，简化模式另用基线上的判定脚本独立重新判定实际 diff 仍是同一模式。分段（platform-spi #81）：`--stage light` 只跑轻量 9 道（commitlint、spotless、table-owners、migrations、script-tests、mocks、gitleaks、trivy-fs、semgrep）并判定模式，`--stage heavy` 只跑重的 5 道（backend-verify、images、diff-coverage-backend、frontend、diff-coverage-frontend）并追加到同一 summary.md（须同一 HEAD 的轻量段在先）；不带 `--stage` 时两段连跑。各道耗时写 `target/local-ci/timings.tsv`。磁盘（Docker 40GB）超过 85% 或机器紧张时先腾资源，否则 OpenSearch 水位与 OOM 会造成假失败。与 `.github/workflows/ci.yml` 同口径，共 14 道（含 images）。全量 verify 段用 `/tmp/shop-full-verify.lock` 排队，别人在跑会等，属正常。脚本已入库（`scripts/ci/`）。
- **合并前读 summary**：以 `target/local-ci/summary.md` 为准（全量 14 道全“通过”；简化模式按上条核对，`merge-check.sh` 无报错），不看后台任务退出码。
- **部署后核对版本**：`tail -n 2 ~/.config/yuanyuan/{env}.releases` 与要发布的提交一致才算部署成功。dev 只经 `scripts/deploy-dev-local.sh`，不手动 compose up。
- **提交**：仓库 voyageseekllc/shopping，提交邮箱 founder@voyageseekllc.com。
- **CMS 发布即失效**：部署后应看到 `shop_buyer_revalidate_total{outcome="ok"}` 随发布增长；仍有 failed 时查两端 `BUYER_REVALIDATE_SECRET` 是否一致与 `shop.buyer-web.internal-url`（5-#592）。

## 附录：“请用户确认”事项汇总

取自 `docs/design-changes/iteration-4.md`（记 4-#）与 `iteration-5.md`（记 5-#）的状态列，另加总纲 §3 点名确认的 4-#398。A–C 为 2026-11-05 汇总（C 原标 63 条，实际 62 条，现去掉已被取代的 3 条），D 为 2026-11-10 新增。共 110 条：需律师 30（A 24 + D1 6）、需财务 11（B 10 + D2 1）、默认已定 69（C 59 + D3 10）。**默认已定的都已按推荐实现（或按推荐暂不做），不回复就保持现状。**

### A. 需律师（24）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 4-#81 | GA4 是否属于州法下的 sharing | 同意层分析类开关，GPC 只关广告 | 按“非 sharing”保持，律师确认 |
| 4-#83 | 政策页数字 | 集中在 `POLICY_FACTS`，运营改配置时须同步改页面 | 定稿前再核对一次 |
| 4-#93 | Your Privacy Choices 图标 | 简化内联图标 | 改用 CPPA 官方图标文件 |
| 4-#141 | 法律主体、邮箱、地址 | VoyageSeek LLC、support@voyageseekllc.com、Sheridan WY 地址，可配置 | 你确认实体与邮箱 |
| 4-#143 | 使用条款高风险条款 | 仲裁、集体诉讼放弃、责任限制等（清单 ★） | 律师定稿 |
| 4-#144 | 隐私政策与保留期限 | 按设计建议值；GA4 保留期须在 GA4 后台设 | 律师与会计确认 |
| 4-#148 | 适用法律 | FAA + 联邦法 + 买家居住州 | 确认注册州后可改指定州 |
| 4-#149 | 上线前审阅清单 | `docs/legal/review-checklist.md` | 逐项过 |
| 5-#40 | 激励评价判定 | 只有实付为 0 记激励，客服赔付不计入 | 不计入 |
| 5-#44 | 邀评邮件内容 | 无促销，带退出链接与地址 | 保持 |
| 5-#87 | 法律保留范围 | 侵权通知自动保留；投诉不保留，2 年匿名化 | 保持 |
| 5-#89 | 反通知等待期 | 默认 12 个工作日（10–14），只适用版权 | 保持 |
| 5-#98 | 重复侵权 | 一期自营不做累计阈值，政策页写明 | 保持 |
| 5-#165 | GPC 与营销同意 | GPC 不改变营销邮件同意 | 保持 |
| 5-#167 | 邀评邮件归类 | TRANSACTIONAL，已具备退出、退订头、地址 | 保持 |
| 5-#170 | 二次延迟回复截止 | 截止 = 上一次发货期限，迟发兜底可超过旧期限 | 保持 |
| 5-#179④ | 首次延迟 3 天窗口模板 | 沿用迭代 3 #50 | 律师确认文案 |
| 5-#191 | 最短回复时间 | 视为同意型最短约 11 小时 | 律师一并看 |
| 5-#200 | 到货邮件归类 | MARKETING，依据是明确订阅，不要求营销同意 | 保持 |
| 5-#201 | 退订与到货邮件 | 撤回营销同意时取消所有等待中的到货通知 | 保持 |
| 5-#206 | 最近浏览与同意 | 未决定时记录，拒绝即删除 | 保持 |
| 5-#210 | 买家资产留存 | 到货订阅行 1 年，收藏到注销 | 保持 |
| 5-#284 | 完工照片隐私 | 删除请求删照片，未终结工单保留到到期 | 保持 |
| 5-#330 | 商业记录豁免 | 17 张表登记豁免；client_ip 不清理；订单收件快照 7 年 | 律师确认豁免与留存 |

### B. 需财务（10）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 4-#21 | 财务报表口径 | 同步 CSV，州 = 子单收货快照 | 财务复核 |
| 4-#22 | AmountCheck 核对项 | 每日逐笔核对付款、退款、账本 | 财务复核 |
| 4-#183 | 退款成功后渠道又报失败 | 不自动冲回，登记异常，线下处理后标记已知悉 | 保持人工 |
| 4-#401 | COGS：入库与盘点差异 | 成本按出库确认；盘点差异等一期不记账部分已由 #403–#406 补齐 | 财务确认剩余口径 |
| 4-#409 | 库存账务 | PURCHASE_PAYABLE 只有贷方，付款分录未做；OPENING_BALANCE_EQUITY 月结手工转 | 财务定付款登记方式 |
| 5-#20 | 服务券收入确认 | 发券一次确认，不按核销分期 | 一期保持，金额大时改分期 |
| 5-#136 | 送装账本 | 服务费随子单确认收入，未单独确认履约义务 | 一期保持 |
| 5-#183 | 期初库存权限 | 独立权限点，授财务，无双人复核 | 保持 |
| 5-#253 | 税务配置 | `tax.registered-states` 为空时行为不变 | **上线前填已登记州** |
| 5-#254 | 经济关联阈值 | 默认 10 万美元或 200 笔，CA、TX、NY 单列，只在页面显示 | 税务顾问核实 |

### C. 默认已定，仅告知（59）

| # | 事项 | 当前实现（已按推荐） |
| --- | --- | --- |
| 4-#24 | 巡检组合 7、8 | 规则已有，一期无清分数据，取空 |
| 4-#68 | 初始化包内容 | 脚本就绪，类目待业务填；运费已按官网口径（Standard $5.95、满 $75 免运费、Expedited $14.95，5-#660–#662） |
| 4-#133 | 拒付风控权重 | 拒付 60、预警 35，≥ 75 BLOCK |
| 4-#135 | 拒付的已退口径 | refund_status = CHARGEBACK，不写退款账本 |
| 4-#155 | MinIO 备份 | 未实现，runbook 建议 mc mirror；生产前定目标 |
| 4-#171 | 预签名主机 | `media.{base}` |
| 4-#173 | 生产 TLS | 网关作 Cloudflare 源站 |
| 4-#179 | 发件显示名 | VoyageSeek |
| 4-#213 | 枚举入参大小写 | 忽略大小写 |
| 4-#283 | 配送备注继承 | 赠品单独成组也继承主商品分组备注 |
| 4-#285 | 废单原因口径 | 换仓记 PRICE_CHANGED，风控挑战记 RISK_CHALLENGE |
| 4-#335 | 再次购买与收据 | 可打印页，不生成 PDF |
| 4-#337 | 商品 → 履约依赖 | 保留，只读 |
| 4-#368 | 日对账开关 | 默认关，生产上线即开 |
| 4-#382 | 退回发件人免费重发 | 每单一次 |
| 4-#387 | 经营汇总口径 | buyers 精确去重，主类目计订单 |
| 4-#398 | 支付 → 用户依赖 | 保留，隐私回执（总纲 §3 点名确认） |
| 5-#8 | 备用码核对 | 纯虚拟订单只核对备用码 |
| 5-#9 | 门店 | 不绑员工；履约 → 商家依赖保留 |
| 5-#13 | 虚拟履约权限 | 自营运营；核销台另授客服 |
| 5-#34 | 评价资格时点 | 子单完成时生成，不是签收即可评 |
| 5-#47 | 商品 → 用户依赖 | 保留，隐私回执 |
| 5-#65 | 按 offer 召回 | 只封禁指定 offer |
| 5-#67 | 召回补救 | 退款免退货；换新进待审核；维修转客服 |
| 5-#91 | 侵权权限与法务角色 | `cs:ip_notice`，预置法务 id 29 |
| 5-#106 | PayPal INQUIRY | 待沙箱核实是否冻结资金 |
| 5-#123 | 送装拆单与运费 | 服务方配送分组不收快递运费 |
| 5-#124 | 未提货的工单终结 | 发货单转回 CARRIER |
| 5-#135 | 服务方权限 | 技师权限不进预置角色 |
| 5-#139 | 送装未做项 | 地区差价、技师排班、拒收拉回等 |
| 5-#160 | 弃购口径 | 只列可买行，不写价格，不发券 |
| 5-#166 | 站内营销提醒 | 默认开，不要求营销同意 |
| 5-#171 | 同意后取消权 | 发货前仍可取消 |
| 5-#172 | 延迟回复免登录链接 | 签名令牌，打开只读，点按钮才提交 |
| 5-#178 | 二期评估 | 拆分顺序 search → notification |
| 5-#182 | 赔付通知 | 挂在 Approved；人工打款到账通知随二期 |
| 5-#190 | 单独封禁 offer | 不联动在途订单，安全类走召回 |
| 5-#203 | 到货通知批大小 | 50 / 分钟 / offer |
| 5-#207 | 游客最近浏览 | localStorage，登录后合并 |
| 5-#221 | 搜索词 PII | 写统计前丢弃疑似个人信息 |
| 5-#224 | 搜索点击信标 | 204，无凭据 |
| 5-#227 | BLOCK 语义 | 带商品隐藏，不带屏蔽整词 |
| 5-#231 | 热搜合成 | 自动，不做人工审核 |
| 5-#233 | 搜索熔断 | 只包买家查询 |
| 5-#234 | 搜索降级 | MySQL 词前缀匹配，并发 8 |
| 5-#236 | 搜索运营权限 | `search:ops`，授自营运营 |
| 5-#238 | sitemap 路径 | 买家站回源后端 |
| 5-#240 | 手动执行白名单 | 见 `JobCatalog`，不开放的写明理由 |
| 5-#243 | 帮助文章内容 | 需运营 review |
| 5-#260 | 合规必发映射 | FTC、召回、订单确认不可停 |
| 5-#271 | 技能包快照 | 上线前须发布首版（见四节） |
| 5-#276 | Key 闲置提醒收件人 | 创建人，停用时转 ops-email |
| 5-#278 | serviceOptions | INCLUDED 不经审核 |
| 5-#282 | 履约 → 用户依赖 | 保留，隐私回执 |
| 5-#338 | 能力位入口 | 写标签（#352），没做双人复核 |
| 5-#348 | 售后修改重提接口 | 保留接口，不加入口 |
| 5-#359 | plat.final_sale | 无理由窗口 0，质量问题转人工 |
| 5-#362 | 工单再升级间隔 | 240 分钟，可在参数页改 |
| 5-#364 | 升级通知 | 发运营邮箱，角色靠工作台待办 |

**不计入（状态列仍有字样，但已决定或已被取代）**：5-#257、5-#258（由 #350–#372 实现）；5-#291（由 #302 处理）；5-#292（由 #331 处理）；5-#116（门禁脚本已跑 paypal-mock）；4-#369（D5 已决定，PR #104）；4-#89（D9：连续 10 次达标后转 error）；4-#198（由 4-#240、#241 处理）；4-#123、4-#124（2026-11-02 已确认）。5-#347 里 CaseSlaJob 的推后由 #362 取代，5-#334 的“未实测”由 #395 取代。2026-11-10 起另不计入：5-#360（由 #500 实现）、4-#237（由 #560 实现）、5-#244（由 #520 实现）、5-#485（赔付券到期提醒改交易类，由 #552 处理）、5-#486（永久失败告知买家，由 #553 处理）；这两条已按推荐实现，记为已决定。

### D. 2026-11-10 新增（切片 N、F2、G、H）

#### D1. 需律师（6）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 5-#453 | 注销后加密载荷保留 | 隐私删除会删该收件人的待重投载荷，但隐私回执与注销确认要保证送达，保留到期（最长约 26 小时）后自动删 | 保持，政策页的保留期限覆盖这一点 |
| 5-#525 | 重大变更的生效日 | 发布即群发 POLICY_UPDATE，邮件写生效日；生效日由运营发布时填 | 重大变更至少在发布 30 天后生效 |
| 5-#551 | 游客工单回复的重投与隐私删除 | 渠道抖动时重投，载荷加密最多 6 小时；游客没有账号，隐私删除按收件人删不到，靠 6 小时到期 | 保持 |
| 5-#547 | 审计日志分类留存 | 一般操作 1 年；资金、税务、库存计价、裁决、隐私、风控与未分类 7 年；法律保留跳过 | 律师与会计一起确认分类 |
| 5-#531 | 同意层文案流程 | 后台改文案即升文案版本，买家站重新询问，新选择带新版本留证；只收纯文本 | 文案改动先过律师再发布 |
| 5-#571 | 政策页多语言 | 政策正文按“内容”处理，每种语言在 CMS 单独发版本，不进界面文案资源 | 按语言整篇维护、整篇审阅，译文审阅后才上线 |

#### D2. 需财务（1）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 5-#538 | 邮编前缀备用税率表 | 已支持 `tax.fallback.zip-rates`，同州最长前缀优先；表是空的 | 财务提供已登记州的前缀表，上线前录入 |

#### D3. 默认已定，或按推荐暂不做（10）

| # | 事项 | 当前实现（已按推荐） |
| --- | --- | --- |
| 5-#453 | 同步重投的排除清单 | 默认都重投，只排除 AUTH_OTP（保持失败 + 503，提示改用社交登录）与 ABANDONED_CART（有自己的扫表任务） |
| 5-#454 | 监听器并发上限 | 连接池的一半（默认 10），压测时复核 |
| 5-#481 | 买家按标签筛选 | 只开放生效、kind = TAG、buyer_visible 的标签（目前只有 Final sale），内部标签不可探测 |
| 5-#492 | 工单只分给在线坐席 | 没人在线不分派，有人上线后接手；`cs.assign.require-online = false` 可退回。**上线说明要写明** |
| 5-#502 | 新扩展点的生产规则 | 调用点与降级都接好，生产上不写规则；业务提出需求再加 |
| 5-#522 | 静态政策回退 | CMS 取不到时显示迁移时的静态文本，CMS 发过新版后回退可能显示旧条款。已按推荐加 P2 日志告警 `shop-policy-static-fallback`（5-#768，随下次 staging / 生产发布生效） |
| 5-#557 | 买家站多实例的缓存失效 | 只有被选中的实例失效，其余靠 60 秒兜底；扩容到多实例或上 CDN 时改为广播 |
| 5-#585 | 交易展示标签追加码 | 未做：订单详情状态、时间线等仍由后端给英文。推荐上第二种语言前追加 `statusCode`、`subTextKey` 等码，保留英文字段兼容 |
| 5-#586 | 第二种语言的 URL | 未做：一期只有 en-US，不读 Cookie，ISR 不变。推荐上第二种语言时用 URL 前缀（/es/…，hreflang），不用 Cookie 选语言 |
| 5-#575 | 后台英文资源 | 后台缺省 zh-CN，en-US 只有菜单与框架 96 条；一期运营只用中文，需要英文时补齐再开放 |

#### D4. VS Mall 改版 · 运费与演示数据（2026-11-10，5-#660–#679）

| # | 事项 | 当前实现 | 推荐 / 需要你决定 |
| --- | --- | --- | --- |
| 5-#660 | 运费按官网口径 | 迁移 V202612226601：Standard 全美 $5.95、Expedited $14.95（只改仍等于原种子值的规则）；`deploy/init/fulfillment.json` 同步 | 已按官网落地 |
| 5-#662 | 满 $75 免 Standard 运费 | FREE_SHIPPING 活动由 `deploy/init/promotion.json` + `init-data.py --only promotions --apply` 建并上线（dev 也用它建，合并部署后由协调人执行） | 已按官网落地 |
| 5-#661 | AK / HI / PR 加价与不配送规则 | 保留 AK / HI / PR $12.99 + 每 16 oz $2.00、军邮 / 关岛 / 美属维京群岛不配送、加急只配本土 | 用户已决定：保留（2026-11-10） |
| 5-#663 / #678 | 时效口径 | 已统一为官网：1–3 个工作日发出（仓库备货 1 天 + 截单），Standard 3–7、Expedited 2–3 个工作日（迁移 V202612226602） | 已落地；AK / HI 是否要更长时效可再定 |
| 5-#664 / #679 | 配送政策页 | 已按官网口径发布第 2 版（V202612226603，静态回退同步）；未群发政策变更通知 | **正式上线前请律师审阅** |

#### D5. VS Mall 改版 · 买家站与验收（2026-11-11，5-#620–#649、#680–#689）

| # | 事项 | 当前实现 | 推荐 / 需要你决定 |
| --- | --- | --- | --- |
| 5-#641 / #680 | 联系邮箱 | 改版时曾按官网改为 founder@；用户 2026-11-11 决定**用 support@voyageseekllc.com**（迁移 V202612226801 改回，买家站缺省值同步）。仲裁退出、隐私请求、DMCA 通知的法定时限从该邮箱收到时起算 | 用户已决定：support@；**须有人每日值守该邮箱** |
| 5-#642 / #681 | 客服时间 | 联系页统一为官网口径：Monday–Friday 9 a.m.–5 p.m. Eastern Time（除美国联邦假日），1–2 个工作日回复 | 用户已决定：按官网（2026-11-11） |
| 5-#643 | 品牌与商品图片 | 取自官网的同类商品示意图 | 见三节 P0：上线前确认授权或换实拍 |
| 5-#647 | 条款页改名 | 条款正文只把站名改为 VS Mall，Last updated 与 `site.legal.terms-version` 不变，不要求买家重新同意 | 用户已同意：按非实质性修改处理（2026-11-11） |
| 5-#647 | 支付后台商家名 | `PAYPAL_BRAND_NAME` 与 Stripe 账单描述仍是旧名 | 见三节 P1：由你在第三方后台修改 |
| 5-#682 | 首页类目入口 | 圆形入口展开为带图的子类目（无带图子类目时用顶层自身），与效果图的多个入口一致 | 已落地 |
| 5-#683 | 详情页包邮提示 | 去掉价格下方的重复包邮提示，保留促销标签与购买区保障清单 | 已落地 |
| — | dev 旧演示商品 | 用户 2026-11-11 决定下架：dev 上货号不以 `VS-` 开头的在售商品经管理后台接口下架（可随时重新上架），只保留官网 12 件演示商品 | 已执行（只影响 dev 数据） |
| — | 偶发测试 | `AdminGovernanceHttpIntegrationTest.retireIsRefusedWhileInstancesRemainAndBatchReportsPerEntity` 在门禁中出现一次 PRODUCT_VERSION_CONFLICT（撤商品标签时） | 已修（PR #20，`ac83f2d`）：标签物化锁定读 offer；同批修了 DelayingTcpProxy 端口竞争与隐私等待时长 |

### D6. 2026-11-12 全量 E2E 跟进（5-#710–#764，均已决定）

| # | 事项 | 当前实现 | 决定 |
| --- | --- | --- | --- |
| 5-#710（E27） | 未收到货 / 丢件退款 | 退全款，含运费与运费税，由卖家承担运费（seller_borne_freight） | 用户 2026-11-11 决定：退全款（主流做法） |
| 5-#763 | 属地备用税率 | `tax.fallback.state-rates` 补 PR 11.50、GU 0、VI 0（只补缺失键）；GU、VI 在运费模板为不配送，0 只是兜底 | 用户 2026-11-13 确认 PR 11.5% |
| — | 客服主管保留封禁权限 | 按现状 | 用户已确认（2026-11-11） |
