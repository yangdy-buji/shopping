# web-seller — 商家后台接口 /api/seller/v1

> 设计：`docs/design/01-总纲/01-用户、商家与权限.md`「商家入驻与商家账号」；页面清单 `docs/design/02-角色与交互/03-商家端（二期）.md`。

- **商家 id 只取会话**：`SellerSessions.current(request).sellerId()`。接口不接受 sellerId 参数，按编号取数据时把会话里的 sellerId 一起传给领域模块校验归属，不属于本商家一律按不存在处理。
- `SellerSessions`（MVC 拦截器，顺序 -100，早于 common 的 AccessInterceptor）：每个请求按数据库复核员工、角色与商家状态，权限变了就地更新会话；不要缓存。
- 每个接口必须标 `@RequirePermission(SellerPermissions.…)`、`@StaffOnly` 或 `@PublicEndpoint`，没标的默认 403。
- 商家的写操作用 `SellerAudit` 记审计，与业务写入同一事务。
- 发邮件时 `SendOptions` 必须指定语言：员工 id 不是买家 id，不能拿去查收件人语言。

## 商家后台业务接口（变更 iteration-5 #1066）
- 发货设置 `SellerShippingController`：发货地址即商家的唯一发货仓（没有就建），中国站省市区名称按区划代码回填，不信前端给的名称。
- 发品 `SellerProductController`：表单转成发品协议文档提交，和开放接口走同一套校验与审核；不另写建商品的路径。
- 报价 `SellerOfferController`、订单 `SellerOrderController`、售后 `SellerAftersaleController`、结算 `SellerSettlementController`、首页 `SellerHomeController`。
- 售后同意退货必须选 `BUYER_SELF` 或 `RETURNLESS`：平台付费面单的钱目前没有向商家扣，不开放。
- 守护 app `SellerIdentityGuardTest`（请求里不得有商家 id、不得写死自营商家）；整链与两商家隔离 app `SellerConsoleIntegrationTest`。新增按编号取数据的接口时在隔离用例里加一条。
- OpenAPI schema 名全局合并，返回体用 `SellerXxxJson` 命名，避免与 web-admin 重名。
- 开通微信支付收款 `SellerApplymentController`（iteration-5 #1072，只给中国站入驻商家）：执照名称和号码取审核通过的资料；请求体全是证件信息，不要记进日志或审计。
- 开票 `SellerInvoiceController`（iteration-5 #1073，只给中国站入驻商家）：返回体带买家抬头，不要记进日志或审计；上传的对象键必须在本商家前缀下。
