# API 与鉴权规范

一期只有一个后端应用，对外接口由四个 web 模块提供；模块之间是进程内调用，没有服务间接口。本页规定对外接口的风格与鉴权方式，各领域分页的接口设计在此基础上展开。

## 1. 接口分组

| 前缀 | 模块 | 调用方 | 鉴权 |
| --- | --- | --- | --- |
| /api/buyer/v1/… | web-buyer | 买家端 buyer-web | 买家会话（部分接口允许游客，如浏览、游客购物车） |
| /api/admin/v1/… | web-admin | 管理后台 admin-web | 员工会话 + MFA + RBAC |
| /api/seller/v1/… | web-seller | 商家后台 | 商家员工会话 Cookie `SHOP_SELLER_SID`（邮箱验证码登录）+ `seller:` 权限点；没有声明权限的接口默认拒绝；商家 id 只取会话（iteration-5 #1065） |
| /open/listing/v1/…、/mcp | web-open | 商家的 Agent、脚本 | 商家 API Key（规范与技能包公开只读） |
| /open/print/v1/… | web-open | 仓库电脑上的面单打印助手（cn-#165） | 自营 API Key，只勾 `label:print`；不进公开接口文档 |
| /webhooks/{渠道}/… | web-hook | Stripe、EasyPost、外部客服工具 | 各渠道签名（接入包按连接验签：支付 `/webhooks/payment/{code}/{连接 id}`、客服工具 `/webhooks/support/{code}/{连接 id}`，旧路径为默认连接的别名，平台 SPI 计划 M5、M2） |
| /api/b2b/v1/… | web-b2b | B2B 官网（Cloudflare Pages Function 同源转发，浏览器不直连） | 边缘密钥 `X-Edge-Key`；匿名或采购商会话 Cookie `SHOP_B2B_SID`（见 §11） |

二期拆分应用时，各模块 api 包中的接口改为远程调用（Feign 或 Spring HTTP Interface），服务间鉴权采用内部令牌或 mTLS，届时在本页补充。

## 2. 风格约定

- REST + JSON，字段名用 lowerCamelCase；资源用复数名词（/orders/{orderNo}），动作类操作用子资源（POST /orders/{orderNo}/cancel）。结算与购物车按组件化协议使用“操作列表”接口（见专题“结算页与购物车组件化协议”）。
- 业务单号对外暴露（orderNo、aftersaleNo），数据库自增或雪花 id 不对外作为路径参数。
- 时间一律 ISO 8601 带时区的 UTC 字符串（如 2026-11-02T15:04:05.123Z）；业务日用 yyyy-MM-dd，口径见总纲第 11 节。
- 金额用对象 {"amount":"19.99","currency":"USD"}，amount 为字符串，避免前端浮点误差；数量同理。
- OpenAPI 3.1 文档由 springdoc 从代码生成，CI 中与上一版比对；前端用生成的 TypeScript 客户端（frontend/api-client），不手写接口定义。

## 3. 响应与错误

成功响应直接返回资源或结果对象，不包一层 {code, data}。失败响应使用统一错误体（与 RFC 9457 Problem Details 兼容）：

```json
{
  "code": "TRADE_PRICE_CHANGED",
  "message": "Prices have changed. Please review your order.",
  "details": { "view": { "...": "最新的结算页数据" } },
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

- code：按总纲第 11 节的错误码前缀登记（如 TRADE\_、PAY\_、INV\_、PROMO\_、AFTERSALE\_、CS\_、OPEN\_、COMMON\_，结算会话用 TRADE\_ 下的子前缀 CHECKOUT\_），前端按 code 分支处理；message 是可直接展示给用户的英文文案；details 可选，携带字段级校验错误或最新视图。
- traceId 来自 OpenTelemetry 当前 Span（Java Agent 不写线程 MDC，取不到时才用 MDC），用于客服与排障；错误体不得含堆栈、SQL 或个人信息。

BizException 到 HTTP 状态码的映射（由 web 模块的全局异常处理器统一完成，领域代码只抛业务异常）：

| 类别 | HTTP | 示例 |
| --- | --- | --- |
| 参数校验失败 | 400 | COMMON\_INVALID\_ARGUMENT（details 列出字段） |
| 未登录或会话过期 | 401 | COMMON\_UNAUTHENTICATED |
| 无权限 | 403 | COMMON\_FORBIDDEN |
| 资源不存在或不属于当前用户 | 404 | TRADE\_ORDER\_NOT\_FOUND |
| 状态冲突、版本冲突、重复提交中 | 409 | CHECKOUT\_VERSION\_CONFLICT、AFTERSALE\_ILLEGAL\_STATE |
| 业务规则不满足 | 422 | TRADE\_PRICE\_CHANGED、INV\_STOCK\_NOT\_ENOUGH、PROMO\_COUPON\_EXPIRED |
| 限流 | 429 | COMMON\_RATE\_LIMITED（带 Retry-After） |
| 上传文件超过大小 / 类型不支持（买家头像，cn-#160） | 413 / 415 | USER\_AVATAR\_TOO\_LARGE、USER\_AVATAR\_TYPE\_UNSUPPORTED |
| 客户端版本过低（小程序 / App，中国站 cn-#28） | 426 | COMMON\_CLIENT\_UPGRADE\_REQUIRED |
| 外部依赖不可用且无法降级 | 503 | PAY\_CHANNEL\_UNAVAILABLE |
| 未预期异常 | 500 | COMMON\_INTERNAL（只返回 traceId） |

## 4. 分页

| 场景 | 方式 | 参数与返回 |
| --- | --- | --- |
| 买家端列表（订单、评价、售后、券等） | 页码 | page、size（≤ 50）；返回 items、total、page、size。前端用“加载更多”或页码均可（变更 iteration-5 #823：按实现回写；订单、评价按页码是主流做法，“最有帮助”等排序也不适合游标） |
| 买家端消息流、时间线（只按时间倒序追加的） | 游标 | cursor、limit（≤ 50）；返回 items、nextCursor（无下一页时为 null） |
| 搜索结果 | 页码 | page、size（≤ 48）；返回 items、total（可为近似值） |
| 管理后台表格 | 页码 | page、size（≤ 100，超过按 100 截断、不报错）、sort；返回 items、total、page、size（即 common 的 PageResult） |
| 导出 | 同步生成（一期） | 行数上限取运行参数 `admin.export.max-rows`（缺省 10000，1–200000，后台可调），超出时返回错误提示缩小筛选范围；记审计、响应 no-store。异步导出任务（创建后轮询状态、下载签名 URL）放二期（变更 iteration-5 #823） |

## 5. 幂等

- 所有产生副作用且可能被重试的 POST 接口支持请求头 Idempotency-Key（客户端生成 UUID）。服务端按（调用方身份、接口、Key）在 Redis 记录 24 小时：处理中的重复请求返回 409，已完成的返回首次结果；同一 Key 带不同请求体返回 422。
- 关键业务另有业务幂等键，以数据库唯一约束兆底：下单 submitToken、支付 txn\_no、退款 (biz\_type, biz\_no)、发品提交 (seller\_id, external\_ref, revision)、webhook 事件 ID。Idempotency-Key 只是入口层的保护，不替代业务幂等。

## 6. 版本策略

- 路径带主版本（v1）。同一主版本内只做向后兼容的变更：加字段、加可选参数、加枚举值（前端必须容忍未知枚举）。
- buyer 与 admin 接口只服务自己的前端，与前端同一仓库同步发布，可以随前端一起演进；但发布顺序为先后端后前端，保证滚动发布期间旧前端可用。
- open 接口是对外契约：破坏性变更发 v2，v1 至少保留 6 个月，并在响应头 Deprecation / Sunset 中提示。

## 7. 买家鉴权

- 登录方式：邮箱验证码；Google 与 Apple 登录（OIDC 授权码 + PKCE，回调由 web-buyer 处理：web-buyer 换码并校验 id\_token 的签名、iss、aud、exp、nonce，只把校验后的身份交给用户模块，领域模块不直接访问身份提供方）。回调带浏览器绑定：发起授权时下发 HttpOnly Cookie（值为 state 的哈希，只发往 `/api/buyer/v1/auth`，10 分钟），回调核对后清除，回调只在发起授权的浏览器里有效（防登录 CSRF 与授权码注入；Apple form\_post 跨站回调的 Cookie 用 SameSite=None；微信网页授权的登录与付款人静默授权同样处理；变更 iteration-5 #1027）。社交账号与已有同邮箱账号合并时，要求对方邮箱已验证，并向该邮箱发验证码确认；Apple 隐藏邮箱按独立邮箱处理。
- 会话：服务端会话，会话数据存 Redis（Spring Session），浏览器只持有随机会话 ID。Cookie 属性：HttpOnly、Secure、SameSite=Lax、Path=/、域为买家站主域。滑动过期 30 天，绝对过期 90 天；支付、改邮箱、改地址等敏感操作要求最近 15 分钟内登录或重新验证。
- 会话管理：登录、改邮箱、登出全部设备时轮换会话 ID；账号页可查看会话列表并远程登出；新设备登录发邮件提醒。
- CSRF：SameSite=Lax + 双提交令牌（可读 Cookie XSRF-TOKEN 与请求头 X-XSRF-TOKEN 一致），对所有非 GET 请求生效。
- 游客：游客购物车用匿名令牌 Cookie（不下单），登录后合并，规则见交易分页。
- 防护：登录、发验证码接口按 IP、邮箱、设备限流，异常时要求人机验证（与风控模块共用）。
- 中国站（2026-12-02 用户批准，23 页 §5.9，未实现）：登录方式按站点参数（中国站为手机号短信验证码 + 微信登录，首次微信登录须绑定手机号并按手机号合并账号；微信换码同 Google / Apple 在 web-buyer 完成）；小程序 / App 用同一套服务端会话，会话 ID 放请求头 `X-Session-Token`，带请求头会话的请求不做双提交 CSRF 校验，但必须带 `X-Client-Type`；`X-App-Version` 低于下限返回 426（变更 cn-#12–#14）。
- 中国站实现（C2-1 cn-#27、C2-2 cn-#28）：登录方式由站点参数 `shop.auth.login-methods` 决定（中国站 `password,phone-otp,wechat,alipay,passkey`，支付宝登录、电脑网页微信扫码、指纹 / 面容登录见 23 页 §5.9、cn-#122、cn-#129、cn-#152；注册与登录分开，密码登录、找回与短信上限见 cn-#97），未开放的方式返回 403 `AUTH_LOGIN_METHOD_DISABLED`。微信登录接口 `POST /auth/wechat/login`（小程序 / App）、`GET /auth/wechat/authorize` 与 `/callback`（公众号 H5）、`POST /auth/wechat/bind-phone`。**请求头会话**：开关 `shop.auth.header-session.enabled`（美国站关、中国站开）；买家接口上 `X-Client-Type` 为 miniprogram / app、不带 `SHOP_SID` Cookie 且路径无 `.` / `..` 段时，会话 ID 从 `X-Session-Token` 读、不做双提交 CSRF（判定只有 common `ClientHeaders.headerSession` 一处），登录响应体返回 `sessionToken`；同一令牌不带 `X-Client-Type` 无效。带 Cookie 的请求照常按浏览器处理。不新增 CORS。**客户端头**：`X-Client-Type`、`X-App-Version` 进日志 MDC 与指标标签；`shop.client.min-version.<type>` 配了时缺版本或低于下限返回 426。

## 8. 管理后台鉴权

- 员工认证（变更 iteration-5 #785，主文档已同步，请用户复核）：`shop.auth.staff-mode=LOCAL`（默认）为邮箱 + 密码（Argon2id）+ 强制 TOTP；`PASSPORT` 为 Passport OIDC（授权码 + PKCE，`max_age=43200`；要不要二次验证由 Passport 按客户端的 `mfaPolicy` 决定，后台不检查 `acr`、只记审计，变更 iteration-5 #1050），不再有 `adminSsoCallback`，也不使用 JWT + 网关，仍是下述 Redis 服务端会话。权限点来自 Passport 令牌声明。本地应急账号（`shop.auth.break-glass.enabled`，默认关）仍可用密码 + TOTP 登录，会话绝对 2 小时并审计、通知。
- 须先改密的员工会话（重置凭证后的首次登录）：改密之前只能访问 `/api/admin/v1/auth/**` 与 `/session`，其余后台接口 403（服务端拦截，不只靠前端跳转）；自助改密成功后其他设备上的会话下线，当前会话保留（变更 iteration-5 #1027）。
- 会话同买家（Redis 服务端会话、HttpOnly Cookie、CSRF），但使用独立的域名与 Cookie；空闲 30 分钟过期，绝对 12 小时。
- 权限：RBAC，角色与权限点见“用户、商家与权限”分页；接口用注解声明权限点，未声明的接口默认拒绝。
- 员工停用或权限变更时立即删除其在 Redis 中的会话。
- 敏感操作（资金、退款、导出个人信息、改配置）记审计日志，部分需双人复核（规则见各领域分页）。管理后台入口可按 IP 白名单或 VPN 限制。

## 9. 开放接口鉴权

- 一期使用商家 API Key：在管理后台“系统设置 / 发品协议 API Key”创建，创建时只显示一次；服务端只存 HMAC-SHA256 哈希（密钥在 Secrets Manager）与前 8 位前缀用于识别；90 天未使用提醒，到期自动失效，支持轮换与吊销。
- 每个 Key 绑定商家与 scope（listing:read、listing:write、listing:publish），可设过期时间；支持轮换（新旧 Key 并存一段时间）与立即吊销。
- 调用方式：请求头 Authorization: Bearer {key}；MCP 同样使用该 Key。按 Key 限流，调用日志记录 Key 前缀、接口、结果。
- 限流与请求体（变更 iteration-5 #855）：公开接口（规范、类目搜索）按来源 IP 限流（`open.rate.public-per-ip-per-minute`，缺省 300 / 分钟）；同一 IP 鉴权失败（缺 Key 或 Key 无效）超过 `open.rate.auth-fail-per-ip-per-minute`（缺省 30 / 分钟）后，本分钟内该 IP 不再校验 Key、直接 429；Key 限流在 scope 判定之前。来源 IP 取经可信代理解析后的地址，开放域名前若有代理型 CDN，须把它的网段加入可信代理，否则所有请求共用少数边缘 IP。`/open/**` 与 `/mcp` 的请求体在传输层先挡（`open.max-body-bytes`，缺省 1 MiB，声明长度过大或实际读到超限即 413，不读进内存）；发品文档 256 KB 的业务上限不变，仍返回 LISTING_DOCUMENT_TOO_LARGE。
- OAuth 2.1 授权码 + PKCE 与动态客户端注册推到二期，届时与 API Key 并存。

## 10. Webhook 鉴权

| 渠道 | 校验方式 | 重放保护 |
| --- | --- | --- |
| Stripe | Stripe-Signature 头，用 endpoint secret 校验 HMAC | 时间戳容忍 5 分钟 + 事件 ID 去重 |
| EasyPost | Webhook 密钥的 HMAC 签名头 | 事件 ID 去重 |
| 外部客服工具 | 厂商提供的签名或共享密钥 | 时间窗 + 事件 ID 去重 |

- webhook 先验签、再落收件箱表（唯一约束去重）、立即返回 2xx，业务处理由异步事件完成；验签失败返回 400 并告警。
- webhook 路径不走会话与 CSRF，在 WAF 中单独设置规则（允许渠道的请求体大小与频率）。

## 11. B2B 官网接口（/api/b2b/v1，变更 b2b-#22、#29、#32）

规格见 22 页 §8。接口只给站点的 Pages Function 调用，浏览器访问站点同源 `/api/b2b/*`，不开 CORS。

- 入口：生产经 `b2b-api.{base}`（网关只放 `/api/b2b/` 与 `/healthz`，其余 404），staging 经 Cloudflare Tunnel 回源到域名方式的同一主机。旧端口方式没有这条路径（404）。
- 边缘密钥：所有请求先过 `EdgeKeyFilter`。`B2B_EDGE_KEYS`（最多 2 把轮换，每把至少 32 字符）未配或不合规 → 503（零售不受影响，启动只记 WARN）；请求头 `X-Edge-Key` 缺失或不对 → 404。`X-Edge-Client-IP` 只在密钥正确、恰有一个且是合法 IP 时采用；网关只在 b2b-api 主机透传这两个头，其余主机与旧端口清空。
- 会话与 Cookie（`SessionConfiguration` 按路径选 Cookie）：采购商登录用 `SHOP_B2B_SID`，聊天访客用 `SHOP_B2B_VID`（`B2bVisitorCookie`，库里只存哈希）；两者都 host-only、HttpOnly、SameSite=Lax、持久 90 天，与买家 `SHOP_SID`、员工 `SHOP_ADMIN_SID` 互不相通。会话空闲 30 天、绝对 90 天，登录先作废旧会话再建，会话里不放姓名，每次请求核对联系人 ACTIVE（被匿名化立即失效）。
- CSRF 与来源：写请求校验双提交令牌（`XSRF-TOKEN` 与 `X-XSRF-TOKEN`）并校验 `Origin` 在 `B2B_ALLOWED_ORIGINS`（https 白名单）；白名单为空只在 local / test / dev 放行，其余环境写请求全部 403。Origin 校验只管 `/api/b2b/`，买家与员工路径不变。
- 请求体：`/api/b2b/**` 一律 256 KB（声明更大 → 413）；multipart 12 MB 只给 `/api/b2b/v1/uploads`，其他路径的 multipart 超过 1 MB 或没有 Content-Length → 413。
- 错误体与协商：错误体一律 `application/json`，不参与内容协商；请求体类型不支持 415、响应类型给不了 406（原为 500，共用 `GlobalExceptionHandler`，零售同样受益）；开关关着的接口 404，先于登录校验（401）。错误码前缀 `B2B_`、`CHAT_`，文案走资源 key，按 `Accept-Language` 出中英文，站点转发页面语言。
- 幂等：写接口（询盘、联系方式卡片）必须带 `Idempotency-Key`，Key 全局唯一，同键换内容 → `COMMON_IDEMPOTENCY_KEY_REUSED`；入口幂等会把响应存 24 小时，所以写接口只回编号，不回买家写的文字。
- 限频与人机：见《非功能与安全基线》§11。
- 客户端：站点 `src/lib` 的类型取自 `frontend/api-client/openapi/b2b.json`，接口变更先改它（以它为准，M5）。

## 迭代 4 实现细化（2026-11，以代码与迁移脚本为准）

明细见代码库 docs/design-changes/iteration-4.md。

- **§7 / §8 来源 IP 与转发头（#120、#160，取代 #54）**：server.forward-headers-strategy = none，由 common TrustedProxyFilter（最先执行）处理：TCP 对端不在可信网段 → 删除全部转发头（Forwarded、X-Forwarded-*），来源 IP / 协议 / 主机取直连值；对端可信 → 合并 X-Forwarded-For，从右往左跳过可信地址取第一个不可信地址（全部可信取最左；遇非 IP 字面量停在报告它的一跳），改写 XFF 为该值并丢弃 Forwarded 与 X-Forwarded-Prefix，再由 ForwardedHeaderFilter 推导 scheme / host / port。可信网段 shop.security.trusted-proxies（TRUSTED_PROXIES，CIDR 逗号分隔），默认 127.0.0.0/8、::1、172.16.0.0/12、192.168.0.0/16，不含 10.0.0.0/8，生产填负载均衡所在子网。接口代码仍取 getRemoteAddr()。网关为边缘节点：realip（set_real_ip_from = GATEWAY_REALIP_FROM，real_ip_recursive on）还原客户端地址后以 $remote_addr 覆盖 X-Forwarded-For，清空客户端自带的 Forwarded / X-Forwarded-Port / X-Forwarded-Prefix；X-Real-IP 仅供排障、后端不采信。
- **§7 / §8 规范化路径（全面 review PR #66、#67）**：鉴权拦截、CSRF 与会话 Cookie 选择一律按 common RequestPaths.of(request) 判断接口区域（解码、去分号路径参数、合并重复斜杠、去 context path，与 Spring MVC 处理器匹配同口径）；禁止用 getRequestURI() 原始串做前缀判断（分号参数与百分号编码可绕过），semgrep 规则 request-uri-in-security 防回归。
- **§7 Cookie 与 CORS（#178）**：会话、XSRF、购物车、设备 Cookie 均 host-only（不带 Domain），买家与后台 Cookie 不跨子域共享；不新增 CORS，唯一跨源请求是浏览器到 media 对象存储（由对象存储应答）。
- **§4 分页（#205）**：size 上限 100（管理后台表格同），超过截断、不报错；OpenAPI 的 size 参数写明上限与截断，不加 maximum。
- **§6 OpenAPI 与枚举（#214）**：只在响应 DTO 上加 enum（admin OfferItem / OfferDetail 的 fulfillmentType、deliveryModes，FreightTemplateItem.deliveryBy，ShipDeliveryRow.deliveryBy；buyer 商品详情 Offer.fulfillmentType）；请求体保持 string（请求加 enum 属破坏性变更），服务端按枚举忽略大小写解析。
- **§9 开放接口限流（#203）**：网关按来源 IP 对 /open/、/skills/ 等限流（默认 10 r/s、突发 20，超限 429）；Webhook 不限流。
- **§3 提示文案 I18N（#230–#236、#239、#260、#263、#265、#270、#271、#274、#275、#277）**：
  - 错误体结构 {code, message, details}、状态码、code 不变；“message 是可直接展示的英文文案”补充为：来源为资源文件 i18n/messages*.properties，由全局异常处理器按 Accept-Language 本地化，一期只有 en-US；前端仍按 code 分支、展示后端已本地化的 message。日志记 code 与 key，不记本地化文本。
  - Locale：AcceptHeaderLocaleResolver，支持列表 shop.i18n.supported-locales（默认 en-US，第一个为默认），不支持的语言回退 en-US；messageSource 不回退系统 Locale，一律按 MessageFormat。
  - 回退链：异常携带的 key → 异常自带英文 → 以错误码为 key → ErrorCode.defaultMessage() → 通用文案，绝不返回空。
  - key 规范：错误默认文案 = 错误码；同码其他文案 CODE.variant（小驼峰）；共用错误码（COMMON_* 及他模块的码）写 CODE.<模块>.<变体>（如 COMMON_INVALID_ARGUMENT.webAdmin.invalidId），避免同名不同文；计价警告 price.warning.CODE[.variant]；同模块同码同文案共用一个 key；资源重复 key 由测试拒绝。
  - CSRF 拒绝与字段校验同样本地化：CsrfFilter 用 key COMMON_FORBIDDEN.common.sessionExpired，JSON 形状与英文不变；Bean Validation 沿用 Hibernate Validator 标准 key（{jakarta.validation.constraints.X.message}），资源文件覆盖项目用到的 NotBlank / NotEmpty / NotNull（偏离 i18n 规划的 validation.size 写法，注解无需改）。
  - 进度：第一阶段机制与计价警告；第二阶段 X 组（商品、发品、搜索、营销、库存、用户、商家、平台配置、web-open）与 Y 组（支付、履约、售后、客服、结算、报表、通知、各渠道、web-admin / web-buyer / web-hook）已迁移。保持原样（记录）：营销 PromoCodeOutcome.message（随交易迁移）、风控配置 JSON 解析错误原文、发品协议 Issue 文案（协议内容，保持英文）。

- **第二阶段 · 交易（#290–#299）**：交易模块全部提示与错误文案改为资源 key（新增 key 前缀：结算变化提示 `price.change.CODE[.variant]`、购物车调整提示 `cart.adjustment.CODE[.variant]`、优惠码结果 `promo.code.*`；共用错误码 `CODE.trade.变体`）。`CheckoutApi.PriceChange`、`CartApi.CartAdjustment`、订单可执行操作 `ActionView` 增加 `messageKey` / `args`（`reasonKey` / `reasonArgs`），构造时仍填英文 message 以兼容 Redis 中的旧结算数据；TRADE_SUBMIT_BLOCKED 的 `details.reason` 同样按 key 解析。营销 `PromoCodeOutcome` 增加原因码（APPLIED / INVALID / CHALLENGE_REQUIRED / FULLY_REDEEMED / EXPIRED / NEW_CUSTOMERS_ONLY / ALREADY_USED）与 key，交易按 key 转述；履约不可配送原因按原因码渲染。web-buyer 按 Accept-Language 解析以上文案，对外错误体与英文不变。semgrep `biz-message-literal` 覆盖全仓主代码。仍保持英文的展示用标签（订单状态与副标题、购物车失效短标签、券不可用原因）与 buyer-web 的 next-intl 一并作为后续“展示文案”切片（#299）。


### 一期收尾（2026-11-03）

明细见代码库 `docs/design-changes/iteration-4.md` #300–#393（PR #91–#94 与设计变更 #393）。

- **operationId 显式命名（#367）**：新增的 web-admin / web-buyer 接口在 `@Operation` 显式写 operationId（如 paymentOps…、paymentReconcile…、savedPaymentMethod…），避免 springdoc 自动编号让已有接口的 operationId 位移造成契约比对噪声。
- **敏感操作要求近期登录（#314、#316）**：改邮箱与注销要求 15 分钟内登录过，否则 401 AUTH_REAUTH_REQUIRED；改邮箱撤销 `POST /api/buyer/v1/auth/email-change/undo` 免登录、令牌一次性、7 天有效。
- **公开接口限频（#303、#304）**：web-buyer `PublicRateLimiter`（Redis 固定窗口，维度值哈希入键，超限 COMMON_RATE_LIMITED 429 + Retry-After，阈值 sys_config `web.rate.*`，Redis 不可用放行）：`POST /privacy/consents` 每 IP 每分钟 60、每访客 / 账号每分钟 20；`POST /privacy/requests` 每 IP 每小时 20、每访客 / 账号每小时 5；`POST /cs/contact` 每 IP 每小时 10、每邮箱每小时 3。
- **登录发起限频与再次登录（#1031，全局 review 2026-12-19 S-06、S-04）**：`PublicRateLimiter.AUTH_START`（`web.rate.auth-start.per-ip`，缺省每 IP 每分钟 120）用于 `GET /auth/{provider}/authorize`、`GET /auth/wechat/authorize`、`POST /auth/wechat/login`；微信内支付用的静默授权 `/auth/wechat/payer` 不限。商品搜索不加应用层按 IP 限频：搜索页由买家站服务端渲染，后端看到的是买家站容器的地址，按 IP 限会限到全站，单 IP 滥用仍交网关防洪桶与 WAF。已登录状态下再次登录（切换账号或重新登录）：新会话建好后吊销被顶掉的设备登录记录；换了账号时清掉上一个账号留在会话里的属性。
- **人机验证错误（#301）**：要求挑战时返回 RISK_CHALLENGE_REQUIRED（带 `challengeProvider` 与 `riskRequestId`），客户端带 `challengeToken` / `captchaToken` 重试；人机验证未启用时维持“稍后再试”（429 + Retry-After）；频率规则触发时 Retry-After、`details.retryAfterSeconds` 与文案按窗口剩余时间给出（变更 iteration-5 #754，见“用户、商家与权限”）。

## 迭代 5 实现细化（2026-11，以代码与迁移脚本为准）

明细见代码库 `docs/design-changes/iteration-5.md`。

- **§3 错误码（#32、#80、#115）**：`REVIEW_*`（`CustomerReviewError`）；`CS_RESTORE_NOT_DUE`、`CS_RESTORE_BLOCKED`、`CS_TAKEDOWN_FAILED`，删除 `CS_FEATURE_UNAVAILABLE`；`PAY_WALLET_ORDER_INVALID`、`PAY_AMOUNT_MISMATCH`；`FUL_CONFIG_INVALID.<变体>`、`FUL_CREDENTIAL_POOL_EMPTY`。
- **分页（#51，偏差）**：评价列表沿用 page / size，规范写游标；“最有帮助”排序不适合游标。
- **§10 webhook（#105）**：PayPal 默认 API 验签；webhook id 或签名头缺失 400，验签接口不可用 5xx。原文须恰好是一个 JSON 对象（#104）。
- **限频（#86）**：`PublicRateLimiter.REPORT`，`web.rate.report.*`。
- **开放接口（#60、#62）**：`/mcp` 共用开放接口限流区，一期 api-key 鉴权，401 带 `WWW-Authenticate: Bearer`。
- **命名（#86）**：OpenAPI schema `CaseReportRequest`、`CaseReportResponse`（与评价的 ReportRequest 区分）。
- **缓存（#24、#72）**：核销令牌、凭证查看 no-store；公开召回接口 no-cache（GET 会下发 XSRF Cookie）。

### 波次 2–3（2026-11-04）

明细见代码库 `docs/design-changes/iteration-5.md`。

- **OpenAPI 文件稳定（#281）**：噪声来自两条写出路径格式不同：测试写出模式用 Jackson 美化，`npm run api:types` 用 `JSON.stringify`。键序原本取决于 Bean 扫描顺序，现由 `springdoc.writer-with-order-by-keys: true` 固定。测试写出模式与 `JSON.stringify(spec, null, 2)` 逐字节相同，`committedOpenApiSpecsAreUpToDate` 改为比对文本。
- **schema 同名防护（#188）**：`openApiSchemaNamesAreUniqueWithinEachGroup` 按分组失败；枚举不算。合并了 web-admin `MoneyJson` 一处既有重名。
- **公开接口**：`/notifications/unsubscribe`（GET 只读、POST 免 CSRF，#152）；`/delay-responses`（令牌、限频、no-store，#172）；`/catalog/search/suggest`（public 60 秒）、`/catalog/search/click`（204，#224、#230）；`/catalog/product-cards`（no-store，#207）；`/catalog/sitemaps/{name}`（#238）；`/help/articles`（public 60 秒，#243）；`/offers/{id}/services`（#137）。
- **限频（#180）**：web-admin `VoucherLookupRateLimiter`（`PublicRateLimiter` 在 web-buyer，不能依赖）。
- **闲置 Key（#276）**：`ApiKeyItem.idle`，只提醒不吊销，见“用户”。
- **DTO 前缀**：`Svc`（#137）、`SearchOps`（#236）、`SkillRelease`（U4）。

### 验收与功能收尾（2026-11-05）

明细见代码库 `docs/design-changes/iteration-5.md`。

- **void 接口（#393）**：Spring void 接口（约 50 个）是 200 空响应体，api-client 把它当成功；此前按 JSON 解析报错，操作已成功、页面却提示失败。
- **错误码清理（#345）**：删 4 个死文案 key、10 个未抛错误码，守护测试通过。
- **非法入参（#413）**：队列设置的非法优先级、非数字员工 id 从 500 改为 400。

### 一期收尾（2026-11-10）

明细见代码库 `docs/design-changes/iteration-5.md`（切片 N #450–#457、F2 #480–#504、G #520–#559、H #560–#588、验证修复 #590–#599）。与上文冲突时以本节为准。

- **§3 语言协商（#561）**：前端 `negotiate.ts` 与后端 AcceptHeaderLocaleResolver 同规则：按 q 值，语言 + 地区精确匹配即返回，其次第一个“同语言且不带地区”的支持项，都没有用缺省（en-GB 不匹配 en-US）。api-client `request` 默认带 `Accept-Language` = `<html lang>`；SSR `serverFetchPublic` 带解析出的界面语言，不透传浏览器请求头。买家端发 en-US、后台发 zh-CN；后端暂无 `messages_zh_CN.properties`，后台拿到的错误文案仍是英文（#578）。
- **新接口**：买家 `GET /catalog/search?tag=`（#481）；后台 `GET /offers?tag=`（#483）、`POST /system/jobs/{job}/replay`（#533）、`POST /cs/cases/{no}/guest-reply`（#551）、发送日志查询（#530）、`/tax/code-mappings`（#539）。新错误码 CMS_PAGE_POLICY_NOT_ARCHIVABLE（#523），沿用模块前缀。
- **内部接口（#526）**：buyer-web `POST /api/internal/revalidate`，共享密钥头，网关屏蔽 `/api/internal/`，不对外。
