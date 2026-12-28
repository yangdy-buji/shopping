# 门店自提实施计划（cn-#144）

> 执行：在本会话逐个切片实现（superpowers:executing-plans），每个切片一个 PR，检查通过即合并，再做下一个。每个切片先写失败的测试，再写实现。

**目标**：中国站买家可以在线付款、到余杭门店自助扫码或由店员核对取货，不付运费。

**做法**：门店关联一个发货点并共用库存；结算按卖家选择“怎么送到”；履约新增自提发货单与交货命令，店员交货和买家自助扫码走同一个命令；订单状态仍由现有事件更新。

**技术**：Java 25、Spring Boot 4、Spring Modulith、MyBatis-Plus、Flyway、Next.js（买家端）、React + Ant Design（后台）。

**规格**：`docs/design/01-总纲/24-门店自提与即时配送.md`

## 全局约束

- 只在中国站生效；开关 `fulfillment.pickup` 缺省关，P5 才打开。旧版小程序不传新字段时一律按快递。
- 不新增模块依赖：交易只经 `fulfillment` 的 api 取自提信息；`store.warehouse_id` 不建外键、不 join。
- 自提单不得产生面单：`auto_label_at` 为空，`ship_mode = PICKUP`。
- 参数：`fulfillment.pickup.hold-days` 7、`remind-before-hours` 24、`extend-max-days` 7、`default-prep-minutes` 120、`self-max-amount` 500。
- 迁移号大于 `V202612229935`；只做前向兼容变更。record 加字段一律末尾追加并保留旧构造器。
- 文案走资源 key；日志、事件、接口错误里不出现姓名、手机号、取货码、标签令牌。
- 部署 www.vsshop.cn 每次都要用户当次同意。

## 重点复查（容易漏的情况）

1. 春节等临时停业期间下单或待取货：预计备好时间和最晚取货时间都跳过停业日。→ P1 `OpeningHoursTest`、P3
2. 买家在店员点交货的同一刻取消：只有一个成功，另一个得到明确提示。→ P3 并发测试
3. 二维码被别人扫、被微信预取链接、买家重复点确认：不泄露信息、不出库、只记一次。→ P4
4. 提交时门店刚好没货：不改从别的仓发货，提示重新确认。→ P2
5. 店员修改门店营业时间或停用门店时还有待取货的订单：已有订单仍能取货和交货。→ P3

## P1 门店资料

**文件**
- 新建 `db/migration/V202612229940__merchant__store_pickup.sql`
- 新建 `modules/merchant/src/main/java/com/yuanyuan/merchant/api/OpeningHours.java` 及测试
- 修改 `MerchantApi`、`MerchantService`、`StoreRow`、`MerchantServiceTest`
- 修改 `StoreAdminController`、`StoresPage.tsx`、`virtualApi.ts`、`virtual.test.tsx`、提示文案、OpenAPI 快照

**产出（后续切片使用）**
- `OpeningHours(Map<DayOfWeek, List<Range>> weekly, Set<LocalDate> closedDates)`；`boolean isOpen(Instant, ZoneId)`；`Instant plusOpenTime(Instant from, Duration work, ZoneId)`；`Instant holdDeadline(Instant readyAt, int openDays, ZoneId)`（第 N 个营业日的最后关门时间；没有营业时间时返回 null）
- `StoreView`、`SaveStoreCommand` 末尾追加 `district, regionCode, phone, PickupSettings pickup`；`PickupSettings(OpeningHours businessHours, OpeningHours staffedHours, Long warehouseId, boolean enabled, boolean selfServiceEnabled, Integer prepMinutes, String note)`，`prepMinutes` 为空取站点缺省

**步骤**
- [x] `OpeningHoursTest`：营业中 / 午休 / 停业日；跨午休、跨夜、跨停业日累计备货时长；保留 7 个营业日；全年无营业时间返回空
- [x] 实现 `OpeningHours`
- [x] `MerchantServiceTest`：中国站地址用 6 位区划码、不要求州代码；开通自提必须有电话、营业时间、发货点；开自助必须先开自提；店员在店时间不得超出营业时间；同一发货点不能关联两家门店；美国站原校验不变
- [x] 迁移、行对象、服务实现；`displayAddress()` 中国地址按“省市区街道”拼接
- [x] 后台接口校验发货点存在且启用（web-admin 调库存 api，不让 merchant 依赖库存）
- [x] 后台页面与前端测试；重新生成 OpenAPI 快照与 api-client
- [x] 相关测试、`ModularityTest`、`check-table-owners.py` 通过后提交

## P2 结算与下单

已完成（后端与买家网页同一个 PR）。以实现为准：动作不带 `sellerId`，接口为 `PickupApi.stores(sellerId, paidAt)`，能不能自提由交易 `SplitStep` 判定；订单用 `ship_mode = PICKUP` 加 `pickup_store_id`、`pickup_store_name`。

- `StockApi.PreviewSourcingQuery`、`SourceAndLockCommand` 末尾追加 `Long fixedWarehouseId`；非空时候选仓只剩它，不够即缺货。
- 履约新接口 `PickupApi.options(PickupOptionsQuery) → PickupOptions`：门店、预计备好时间、能否自助、不可选原因与缺货行；展示和提交校验共用。
- 商品关闭自提：平台标签 `plat.no_pickup`，用现有后台标签页（不加列、不改商品页）。
- 结算动作 `SetFulfillMode(sellerId, mode, storeId)`、`SetPickupContact(name, phone)`；会话按卖家保存；`SplitPlanner` 分组键加“怎么送到”；自提运费在查询模板之前定为 0，不参与包邮。
- 订单存 `fulfill_mode`、`store_id`、门店快照与取货人；买家网页结算页的选择控件。
- 测试：整单有货才可选并列出缺货；换方式后选择不丢；包邮券不消耗；门店没货时提交被拒且不换仓；赠品；旧客户端仍为快递。

## P3 履约与后台

已完成。以实现为准：`cannotPrepare` 收不能再卖的行号；取货页是独立的“门店自提”（`/fulfillment/pickups`），不并入核销台；PickupReady、PickupExpiring 已发出，通知在 P4 接入。

P3 复核时发现、已在 P4 处理：

- 交货会发 `PackageShipped` 与 `OrderDelivered`，现有“已发货 / 已送达”站内信和邮件会发给自提买家，要屏蔽或换文案。
- 改派只看已建好的发货单，建单前拦不住；改为按订单 `ship_mode` 判断。

- 表 `pickup_order`；`DeliveryStatus` 加 `PENDING_PICKUP_PREP`、`READY_FOR_PICKUP`，逐个核对所有引用处。
- `PickupDeskApi`：`list`、`markReady`、`cannotPrepare(lines, reason)`、`lookup`、`handOver(HandOverCommand)`、`recordHandedOver`、`extend`、`reissueLabel`、`confirmExpired`；权限 `fulfillment:pickup`。
- `handOver` 是唯一的交货入口：条件更新 + 售后、争议、到期检查，发现有事件 `PackageShipped` / `OrderShipped` / `OrderDelivered`。
- 交易取消前同步问履约是否已交货；“无法备货”勾选的商品不回可售库存。
- 任务 `fulfillment.pickup-expiry`：提醒、到期退款（自助门店先转人工确认）、争议或售后期间暂停。
- 后台“自提订单”页、标签打印、核销台识别取货码。
- 测试：不生成面单；取消 / 交货 / 到期三方并发；停业日顺延；停用门店后仍可取货。

## P4 买家端与外围

已完成（后端与买家网页同一个 PR；小程序页面在 uxapp 单独做）。以实现为准：订单详情加 `pickup`；取货码与扫码接口由履约 `BuyerPickupApi` 提供；申请退货加 `pickupAddressId`；自提订单不发“已发货 / 已送达”站内信与邮件；改派按订单 `ship_mode` 拦截；开启自助的门店备好后取消要等店员确认。

- `GET /orders/{orderNo}/pickup-code`、`GET /pickups/{token}`、`POST /pickups/{token}/confirm`；扫码页 `/pickup/[token]`（登录后返回本页）。
- 订单详情的自提信息；`OrderActionPolicy` 隐藏改地址、查看物流、确认收货。
- 通知：已备好、到期前、到期退款、无法备货。
- 售后取件地址必须另选；七天无理由与自动完成从交货起算；自提单不提供补发。
- `WechatShippingListener` 交货时按 `PICKUP` 上传，含 `OrderClosed` 补传。
- 接口文档重新生成，并告知小程序侧。

## P5 果蔬规则、验收与开放

用户 2026-12-28 定的规则见设计 24 页 §2 第 6–9 条。

- [x] 每日截单与次日可取时间；逾期不退款、进待处理催领；标签改 100×150 毫米（与顺丰面单同一种纸）
- [x] 店员查看取货人完整电话（催领用），每次查看记审计（cn-#146）
- [x] 结算页写明预计可取时间与“逾期不退款”，付款前勾选同意，服务端校验并记到订单
- [x] 付款后的取消入口收进“更多”
- [x] 截单后不能自己取消；逾期未取由店员结案，不退款（cn-#148、#149）
- [x] 果蔬（cn-#145）：放开上架限制、不支持七天无理由、48 小时内按质量问题只退款
- [x] 果蔬只能自提（cn-#147；部署前不要上架真实果蔬，线上旧版可以被快递下单）
- [x] 补差价：备好时填金额，不能自助取走，店员确认已收才交货
- [x] 退差价：交货后店员按金额部分退款，累计有上限
- [x] 逾期短信（只有手机号的买家也能收到），映射缺省停用
- [ ] 用户在阿里云申请短信模板，审核通过后启用

- 测试环境按设计 §8 全部 11 条演示并留记录；真实小程序订单核对微信侧显示和上传时限。
- 用户提供：真实库存、门店电话、营业时间、店员在店时间、打印机、短信模板。
- 配送政策页改为提供门店自提；经用户同意后打开开关。
