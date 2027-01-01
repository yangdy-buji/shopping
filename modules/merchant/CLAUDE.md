# merchant — 商家

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
商家。详见设计分页：01-用户、商家与权限。

## 包结构
- `com.yuanyuan.merchant.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.merchant` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.merchant.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `MerchantApi`：`getSeller`、`getShop`；常量 `SELF_SELLER_ID = 1`、`SELF_SHOP_ID = 1`（一期唯一的自营卖家与店铺，迁移脚本预置）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: merchant）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `MerchantApi` 追加门店：`listStores`、`getStores`、`canRedeemAt`（属于该卖家且 ACTIVE）、`saveStore`（新建 / 按 version 修改；字段与时区校验，文案 key COMMON_INVALID_ARGUMENT.merchant.store*）；`StoreView.displayAddress`
- 表 store（V202612223262，预置自营默认门店 id 1，占位地址）；`StoreRow` / `StoreMapper`
- 一期不建员工门店绑定（staff_store）与 StoreChanged 事件（#9）
- 测试 `application/MerchantServiceTest`（门店校验、canRedeemAt）

## 门店自提（变更 cn-#144，设计 24 页 §5）
- `StoreView` / `SaveStoreCommand` 追加区县、区划代码、电话与 `PickupSettings`（营业时间、店员在店时间、关联发货点、自提与自助开关、备货时长、取货说明、地图位置与照片 `StorePlace`，cn-#151）；`SaveStoreCommand.pickup` 为 null 时保留已有设置
- `OpeningHours`：营业中判定、按营业时间累计备货时长、保留到第 N 个营业日关门；库内 JSON 由 `OpeningHoursJson` 读写
- 中国站地址要 6 位区划代码、不要邮编，`state` 存省级名称；美国站校验不变
- `warehouse_id` 只存库存仓库编号，一个发货点只属于一家门店（唯一键）；仓库是否存在、是否启用由 web-admin 校验（本模块不依赖库存）

## 多商家打底（变更 iteration-5 #1063）
- `seller.cooperation_mode`（SELF / CONSIGNMENT / MARKETPLACE），`SellerView.cooperationMode`；交易下单时读取并快照

## 商家公示与资料定期复核（变更 iteration-5 #1069）
- `SellerOnboardingApi.disclosure`：取最近一次审核通过的资料给买家看；住宅地址只给省州与国家（`ProfileRules.publicAddress`），美国站不返回税号
- `ProfileReviewService` + `ProfileReviewJob`（`merchant.profile-review`）：到期前 30 天与到期各发一次 `SellerProfileReviewDue`，到期满 10 天没确认发 `SellerSuspended` 并暂停；期限 `shop.seller.profile-review-days`
- 只有逾期造成的暂停（`seller.suspend_reason`）会在确认后自动恢复，运营手动暂停的不会
- 测试：`ProfileRulesTest`；app `SellerConsoleIntegrationTest`
- 执照公示与报送身份信息（#1073）：`SellerOnboardingApi.licenseFile`、`marketplaceIdentities` 都只取审核通过的资料，且只含平台入驻商家

## 同城即时配送设置（变更 cn-#170）
- `StoreView` / `SaveStoreCommand` 末尾追加 `InstantSettings`（开关、按距离分档的 `InstantTier`、起送价、备货时长）；`SaveStoreCommand.instant` 为 null 时保留已有设置。发货点、营业时间、电话、坐标用 `PickupSettings` 里的同一份，不要求开通自提
- 库内 `instant_settings` JSON 由 `InstantSettingsJson` 读写，金额存字符串、带币种；分档须由近到远、费用不递减
