# web-buyer — 买家接口 /api/buyer/v1

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
买家接口 /api/buyer/v1。详见设计分页：16-工程与规范/02-API 与鉴权规范；02-角色与交互/01-买家端。

## 包结构
- `com.yuanyuan.web.buyer.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.web.buyer` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.web.buyer.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `/api/buyer/v1/auth`：`otp/send`、`otp/verify`、`session`、`logout`、`logout-all`、`sessions`（列表 / 远程登出）、`sessions/revoke?token=`（“不是我”）、`providers`、`{google|apple}/authorize`、`{provider}/callback`、`social/bind`
- `/api/buyer/v1/addresses`：列表、新增、编辑（version）、删除、`verify`
- `/api/buyer/v1/catalog`（公开，`catalog/CatalogController`）：`home`（首页楼层，Cache-Control public 60 秒）、`categories`（前台类目树，public 60 秒）、`search`（搜索与类目列表，`attr=attrId:valueId` 可重复，`fulfillmentType` 取商品模块的 PHYSICAL / VOUCHER / CREDENTIAL，`page × size ≤ 1000`，no-store；索引数据来自商品、价格、库存的真实实现，见 search 模块）；这些 GET 不下发 XSRF Cookie，可缓存响应不带 Set-Cookie
- 会话：滑动 30 天 / 绝对 90 天，Cookie `SHOP_SID`；登录时轮换会话 id；设备 Cookie `SHOP_DID`
- OIDC（`auth/OidcClient`）：授权码 + PKCE，在这里换码并校验 id_token（签名、iss、aud、exp、nonce），只把校验后的身份交给 user；客户端 id 为空的提供方不启用
- id 一律以字符串返回（雪花 id 超出 JavaScript 安全整数）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、user、merchant、product、inventory、search、listing、trade、promotion、payment、aftersale、fulfillment、cs、settlement、notification、report。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: web-buyer）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不编排资金链路（由交易模块 CheckoutApplicationService 完成）；不另写一套可执行操作判定，原样透传各领域 ActionPolicy
