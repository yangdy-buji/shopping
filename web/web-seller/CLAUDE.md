# web-seller — 商家后台接口 /api/seller/v1

> 设计：`docs/design/01-总纲/01-用户、商家与权限.md`「商家入驻与商家账号」；页面清单 `docs/design/02-角色与交互/03-商家端（二期）.md`。

- **商家 id 只取会话**：`SellerSessions.current(request).sellerId()`。接口不接受 sellerId 参数，按编号取数据时把会话里的 sellerId 一起传给领域模块校验归属，不属于本商家一律按不存在处理。
- `SellerSessions`（MVC 拦截器，顺序 -100，早于 common 的 AccessInterceptor）：每个请求按数据库复核员工、角色与商家状态，权限变了就地更新会话；不要缓存。
- 每个接口必须标 `@RequirePermission(SellerPermissions.…)`、`@StaffOnly` 或 `@PublicEndpoint`，没标的默认 403。
- 商家的写操作用 `SellerAudit` 记审计，与业务写入同一事务。
- 发邮件时 `SendOptions` 必须指定语言：员工 id 不是买家 id，不能拿去查收件人语言。
