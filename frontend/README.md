# 前端

npm workspaces：`buyer-web`（Next.js App Router）、`admin-web`（React + Vite + Ant Design）、`api-client`（共用的接口调用封装与 OpenAPI 生成类型）。
规格：`docs/design/01-总纲/16-工程与规范/03-买家端前端架构.md`、`02-API 与鉴权规范.md`。

## 接口调用

- 一律经 `@yuanyuan/api-client` 的 `request()`；接口类型由 `npm run api:generate` 从后端 OpenAPI 生成，不手写接口定义。
- 同域调用，浏览器自动携带 HttpOnly 会话 Cookie；非 GET 请求自动带 `X-XSRF-TOKEN`；有副作用的 POST 传 `idempotencyKey: newIdempotencyKey()`。
- 失败统一抛 `ApiError`：按 `code` 分支处理；`message` 是后端给出的、可直接展示的英文文案；`fieldErrors` 用于表单字段错误；`traceId` 展示给用户，便于客服排查。
- 金额是 `{ amount: string, currency }`，只用 `formatMoney` 展示，前端不做金额运算。
- 买家端数据边界：公开数据由 Next 服务端用 `serverFetchPublic` 经内网获取（不带会话、可缓存）；个性化与写操作在浏览器直接调用 `/api/buyer`。不在 localStorage 存令牌或个人信息。

## 加载、空数据与错误状态

| 场景 | 买家端 | 管理后台 |
| --- | --- | --- |
| 路由加载 | `loading.tsx` → `PageSkeleton` 骨架屏 | `Spin` / 表格 `loading` |
| 按钮提交 | `<Button loading>`（禁用 + aria-busy），防重复提交 | `<Button loading>` |
| 空数据 | `EmptyState`，给出下一步操作 | `Empty` |
| 可恢复错误 | `ErrorState`（message + traceId + 重试） | `Result` / `message.error`，带追踪号 |
| 未登录（401） | 跳登录，登录后回到原页面 | 跳 `/login` |
| 无权限（403） | — | `/403` 页 |
| 不存在（404） | `not-found.tsx` | `NotFoundPage` |

不使用全屏遮罩阻塞操作；不在错误中展示堆栈或技术细节。TanStack Query 对 4xx 不重试。

## 无障碍（WCAG 2.1 AA，买家端）

- 基础组件在 `buyer-web/src/components/ui/`：所有输入有可见标签，错误用 `aria-describedby` 关联，焦点样式始终可见，触控目标 ≥ 44px。
- 颜色只用 `globals.css` 的设计令牌（已校验对比度）。
- CI 中 Playwright + axe 对关键页面检查，serious / critical 问题阻断合并；新页面须加入 `e2e/` 冒烟。

## 安全

- 结算与支付路由（`/checkout`、`/pay`）由 `src/proxy.ts` 设置严格 CSP（nonce）与 `no-store`，不加载任何第三方脚本；允许的脚本登记在 `docs/security/payment-page-scripts.md`。
- 带会话的页面一律 `Cache-Control: no-store`。
