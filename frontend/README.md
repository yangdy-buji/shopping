# 前端

npm workspaces：`buyer-web`（Next.js App Router）、`admin-web`（React + Vite + Ant Design）、`api-client`（共用的接口调用封装与 OpenAPI 生成类型）。
规格：`docs/design/01-总纲/16-工程与规范/03-买家端前端架构.md`、`02-API 与鉴权规范.md`。

## 接口调用

- 一律经 `@yuanyuan/api-client` 的 `request()`；接口类型由 `npm run api:generate` 从后端 OpenAPI 生成，不手写接口定义。
- 同域调用，浏览器自动携带 HttpOnly 会话 Cookie；非 GET 请求自动带 `X-XSRF-TOKEN`；有副作用的 POST 传 `idempotencyKey: newIdempotencyKey()`。
- 失败统一抛 `ApiError`：按 `code` 分支处理；`message` 是后端给出的、可直接展示的英文文案；`fieldErrors` 用于表单字段错误；`traceId` 展示给用户，便于客服排查。
- 展示错误文案用 `errorMessage(e, 兜底)`（ApiError 取 message，其他异常用兜底，不展示内部信息）；买家端通用兜底为文案 `common.genericError`（`useTranslations("common")`）。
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

随参数（页签、选择）变化的请求在 effect 清理时作废旧请求、丢弃晚到的响应；切换参数时同时清空上一次的错误（买家端订单列表、我的券、改地址试算）。

## 无障碍（WCAG 2.1 AA，买家端）

- 基础组件在 `buyer-web/src/components/ui/`：所有输入有可见标签，错误用 `aria-describedby` 关联，焦点样式始终可见，触控目标 ≥ 44px。
- 颜色只用 `globals.css` 的设计令牌（已校验对比度）。
- CI 中 Playwright + axe 对关键页面检查，serious / critical 问题阻断合并；新页面须加入 `e2e/` 冒烟。

## 安全

- 结算与支付路由（`/checkout`、`/pay`）由 `src/proxy.ts` 设置严格 CSP（nonce）与 `no-store`，不加载任何第三方脚本；允许的脚本登记在 `docs/security/payment-page-scripts.md`。
- 带会话的页面一律 `Cache-Control: no-store`。

## 商品详情（/p/{familySlug}-{familyId}?v={productId}）

- 状态码在 `src/proxy.ts` 决定（`lib/product-route.ts`）：先调后端路由判定接口，slug 或变体参数不规范 301、封禁 410（重写到 `/product-unavailable`）、不存在 404；页面只渲染 200。
- 页面服务端动态渲染，每次请求取当前有效价与可售（不缓存，改价下一次刷新即生效，设计变更 #90）；变体切换是普通的 `?v=` 链接（可分享、可抓取、软导航）。
- 价格展示与 JSON-LD 的规则在 `lib/product.ts`：划线价标注 Was / MSRP，限时价截止按站点业务日时区，隐藏价格不输出金额；JSON-LD 转义 `<`。

### 走查与手机视口（需要真实后端，变更 iteration-5 #394、#395）

`e2e/walk-buyer.spec.ts`（买家关键页面，只跑 desktop）、`e2e/walk-admin.spec.ts`（管理后台最小集，只跑 desktop，地址 `E2E_ADMIN_URL`）、`e2e/mobile-viewport.spec.ts`（iPhone 14 视口、Chromium，只跑 mobile，`E2E_SHOT_DIR` 保存截图）。环境变量同 `aftersale.spec`。配了 `E2E_COMPOSE_PROJECT` 时 global-setup 每轮清理付款风控计数（`pay:fail:*`、`pay:block:*`），线下退款用例提交前再清一次（`support/channels.ts`，变更 iteration-5 #455）。`risk:v:SEND_OTP|SIGN_UP:IP|DEVICE:*` 不在清理范围，同一小时跑很多轮仍可能 429，这时手工清。通知模板核对见 `scripts/demo/iteration-6/mail-templates.py`。

### 详情页 E2E（需要真实后端）

`e2e/product.spec.ts` 经管理后台接口建品、改价、下架、封禁，未设置 `E2E_BACKEND_URL` 时跳过（CI 前端作业没有后端）。本地运行：

```bash
# 1. 独立的 MySQL / Redis（不要动 compose 项目 shop / shop-staging），后端用新库启动，员工初始密码自定
java -jar app/target/shop-app.jar --spring.profiles.active=web,worker,local --server.port=28080 \
  --management.server.port=28081 --shop.bootstrap.admin-email=admin@example.test --shop.bootstrap.admin-password=<初始密码>
# 2. buyer-web 指向该后端
cd frontend/buyer-web && npm run build && API_INTERNAL_URL=http://localhost:28080 SITE_URL=http://localhost:3105 npx next start -p 3105
# 3. 运行（首次登录绑定 TOTP，密钥与会话存在 buyer-web/.e2e-auth/，不入库）
E2E_BASE_URL=http://localhost:3105 E2E_BACKEND_URL=http://localhost:28080 E2E_ADMIN_PASSWORD=<初始密码> npx playwright test
```

对 dev（经网关，含 OpenSearch，“从搜索进入详情”用例也会运行）：管理后台端口不转发 /api/buyer，另设买家接口地址；
TOTP 已绑定时用 `E2E_ADMIN_TOTP_SECRET` 传入密钥：

```bash
E2E_BASE_URL=http://localhost:8000 E2E_BACKEND_URL=http://localhost:8001 E2E_BUYER_API_URL=http://localhost:8000 \
  E2E_ADMIN_PASSWORD=<dev.secrets 中的初始密码> npx playwright test e2e/product.spec.ts
```

### 结算 E2E（需要真实后端、经网关的买家站与 Mailpit）

`e2e/checkout.spec.ts`：买家 OTP 登录（验证码从 Mailpit 读）→ 加购 → 结算页显示运费、销售税与应付 → 未配置 Stripe 可发布密钥时“支付未配置”且 Pay 禁用
→ 同一会话经后端提交到 stripe-mock 收银台 → 支付结果页显示状态。浏览器直接调用同域 `/api/buyer`，所以 `E2E_BASE_URL` 必须是经网关的买家站；缺任一变量时跳过：

```bash
E2E_BASE_URL=http://localhost:8000 E2E_BACKEND_URL=http://localhost:8001 E2E_BUYER_API_URL=http://localhost:8000 \
  E2E_MAILPIT_URL=http://localhost:8025 E2E_ADMIN_PASSWORD=<dev.secrets 中的初始密码> npx playwright test e2e/checkout.spec.ts
```

## 多语言

- 买家端（next-intl）：文案在 `buyer-web/messages/en-US.json`，组件里 `useTranslations("命名空间")` / 服务端 `await getTranslations(...)`；新增客户端组件的命名空间登记在 `buyer-web/src/i18n/scopes.ts`；日期与金额用 `src/lib/format.ts`、`formatMoney(m, locale)`。
- 管理后台（react-i18next）：`t("中文原文")`（从 `src/i18n` 导入），原文登记在 `admin-web/src/locales/zh-CN.json`。
- 两端的 ESLint 都开着 `i18next/no-literal-string`（error），另有补充扫描测试；加一种语言的步骤见 `docs/design-changes/i18n-plan.md` §5。
