# web-open — 开放接口 /open/… 与 MCP

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
开放接口 /open/… 与 MCP。详见设计分页：03-商品/01-Agent 发品与发品协议；API 与鉴权规范 §9。

## 包结构
- `com.yuanyuan.web.open.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.web.open` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.web.open.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `/open/listing/v1`（`ListingOpenController`）：`GET spec?categoryId=`（公开，ETag + If-None-Match → 304，Cache-Control 10 分钟）、`GET categories?query=&limit=`（公开，limit 默认 10 最大 50，按相关度排序）、`POST validate`（listing:write）、`POST submissions`（listing:write，请求体 text/markdown 或 {"markdown"}，可带 Idempotency-Key）、`GET submissions/{no}`、`GET submissions`（listing:read 或 write）、`POST submissions/{no}/withdraw`
- `/open/print/v1`（`print/LabelPrintController`，scope `label:print`，`@Hidden`）：面单打印助手领取、取 PDF、回报（cn-#165，`scripts/print-agent`）
- 技能包与发现（`SkillPackController`，公开）：`/skills/listing/{v1|latest|已发布版本号}/…`（有发布记录后由不可变快照下发，变更 iteration-5 #271；只有已发布的固定版本目录长缓存）（含 listing-skill.zip 与 .sha256）、`/.well-known/agent-skills.json`、`/llms.txt`；公网根地址 `shop.open.public-base-url`（环境变量 `OPEN_PUBLIC_BASE_URL`，域名方式下由部署公共函数推导为 `https://open.{base}`，docs/runbook/domains.md），未配置取请求根地址
- 鉴权（`auth` 包）：`ApiKeyInterceptor` 拦 /open/**，默认拒绝；每个接口用 `@OpenAccess(public_ = true)` 或 `@OpenAccess(scopes = …)` 声明；`Authorization: Bearer <key>` 经 `OpenApiKeyApi.authenticate`；调用日志只记 Key 前缀
- 限流（`OpenRateLimiter`，Redis 固定窗口，sys_config 可调）：每 Key 每分钟 120、validate 每商家每分钟 60、submit 每商家每日 500 / 同一 externalRef 每日 20（业务日 LA），超限 429 + Retry-After
- 错误码 `OpenError`（OPEN_UNAUTHENTICATED 401、OPEN_SCOPE_MISSING 403、OPEN_RATE_LIMITED 429）；OpenAPI 分组 open 提交在 `frontend/api-client/openapi/open.json` 并做破坏性变更比对；公网经网关只转发 `/v3/api-docs/open`（#114）；spec 响应的 `frontmatterSchema` 为对象，`frontmatterJsonSchema` 字符串已弃用（#103）
- 提交通过同步校验后，文档中的外部图片由商品模块转存到对象存储（失败 422 + IMAGE_FETCH_FAILED，不占用 revision），之后在同一事务内转换为 offer 草稿与产品提交（商品模块 `CatalogListingConverter`）；本模块只做鉴权、限流与协议适配

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、user、merchant、product、inventory、search、listing、trade、promotion、payment、aftersale、fulfillment、cs、settlement、notification、report。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: web-open）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不编排资金链路（由交易模块 CheckoutApplicationService 完成）；不另写一套可执行操作判定，原样透传各领域 ActionPolicy

## 2026-11-02 全面 review（分支 refactor/review-edge）
- `ApiKeyInterceptor`：scope 判定为“满足其一即可”（Stream noneMatch）；未声明 `@OpenAccess` 默认拒绝；`/open/**` 拦截器路径匹配与处理器匹配同口径（不依赖原始 URI）
- `OpenIdempotency`：`IdempotencyStore.Begin`（sealed）用 switch + record 模式穷举
- 风险：公开接口（spec、categories）与未认证请求不限流（已在 iteration-5 #855 补上，见文末）


## 一期收尾切片 O（2026-11-03，变更 iteration-4 #384）
- `POST /open/listing/v1/uploads`（`listing/ListingUploadController`，listing:write，与校验共用限频）：图片预签名 PUT，返回 uploadId、uploadUrl、method、须带的 headers；文档用 images[].uploadId 引用（上文“未做：uploadImage”已交付，MCP 仍为迭代 5）

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #60–#63）
- 发品 MCP：`POST /mcp`（`listing/ListingMcpController`，@Hidden，不进 OpenAPI）。手写 MCP Streamable HTTP 的无状态子集（选择理由见 #60）：一条 JSON-RPC 消息 → 一个 application/json 响应；通知 / 客户端响应 202；GET / DELETE 405；不发 Mcp-Session-Id；方法 initialize（协议版本 2025-11-25 / 2025-06-18 / 2025-03-26 协商）、ping、tools/list、tools/call，其余 -32601；MCP-Protocol-Version 不受支持 400；带 Origin 头须在 `shop.open.mcp.allowed-origins` 或公网根地址内（否则 403）
- 鉴权：`ApiKeyInterceptor` 同时拦 `/mcp`（控制器级 `@OpenAccess(scopes = {listing:read, listing:write})`，401 带 `WWW-Authenticate: Bearer`）；工具逐个判 scope（`ListingMcpTools`）：search_categories / get_listing_spec 任一 listing scope；validate_listing / submit_listing / withdraw_listing / upload_listing_image 需 listing:write；get_listing_status / list_listing_submissions 需 read 或 write
- 工具结果：structuredContent（JSON 对象）+ content[0].text（同一 JSON）；业务错误（BizException：scope、限频、版本冲突、单号不存在等）为 `isError: true` 的工具结果 {code, message, details}；工具不存在 / 参数缺失或类型错误为 JSON-RPC -32602
- 同一实现：`listing/ListingOpenService`（限频档位、入口幂等 OpenIdempotency、调用方 ClientType）由 REST 控制器（API）与 MCP 工具（MCP，写入 listing_submission.client_type）共用；REST 行为与 open.json 不变
- 网关：域名方式 open.{base} 与旧端口 8000 均转发 `location = /mcp`（共用开放接口每 IP 限流区）；`SecurityHeadersFilter` 覆盖 /mcp
- 技能包 1.3.0（SKILL.md MCP 工具表、CHANGELOG）；agent-skills.json `mcp.available = true`、`transport = streamable-http`；llms.txt 链接 /mcp
- 测试：app `ListingProtocolIntegrationTest#mcpServerExposesTheSameProtocolWithPerToolScopes`（协议级：401 + 质询头、版本协商、202 / 405 / 400 / 403、-32700 / -32601 / -32602、tools/list、只读 Key 写工具 isError、validate → submit（client_type = MCP）→ status → list → withdraw、入口幂等、版本冲突、限频工具错误、发现文件）

## 全局 review 中优先级（变更 iteration-5 #855）
- 请求体上限：`OpenWebConfiguration` 注册 common `BodyLimitFilter`（`/open/`、`/mcp`，sys_config `open.max-body-bytes` 缺省 1 MiB，413）；发品文档 256 KB 仍由商品模块判 LISTING_DOCUMENT_TOO_LARGE
- 限流：公开接口 `OpenRateLimiter.publicPerIp`（`open.rate.public-per-ip-per-minute`，300）；鉴权前 `rejectIfAuthFailuresExceeded`（只读，`open.rate.auth-fail-per-ip-per-minute`，30），失败后 `authFailed` 计数；`perKey` 在 scope 判定之前。来源 IP 为 `getRemoteAddr()`（TrustedProxyFilter 已解析）
- 测试：`auth/ApiKeyInterceptorTest`、`auth/OpenRateLimiterTest`；app `ListingProtocolIntegrationTest#oversizedBodiesAreRejectedBeforeTheyAreRead`
