# 支付页脚本清单（PCI DSS 4.0.1 6.4.3）

依据：买家端前端架构 §5。结算与支付路由（`/checkout`、`/pay`）只允许加载下列脚本，变更需评审并更新本清单与 `frontend/buyer-web/src/proxy.ts` 中的 CSP。

| 脚本 | 来源 | 用途 | 授权理由 | 完整性保障 |
| --- | --- | --- | --- | --- |
| Next.js 框架与应用脚本 | 'self'（带每次请求的 nonce） | 页面渲染 | 自有代码 | CI 构建产物；CSP nonce |
| Stripe.js / Payment Element | https://js.stripe.com | 卡信息输入（iframe，保持 SAQ A） | 支付必需 | Stripe 官方域名；CSP 白名单；违规上报 |
| PayPal JS SDK（Buttons） | https://www.paypal.com（按钮 iframe 与接口同源；沙箱另有 https://www.sandbox.paypal.com，图标 https://www.paypalobjects.com） | PayPal 付款（买家在 PayPal 窗口登录批准，本站不接触 PayPal 账户信息） | 支付必需（迭代 5 切片 5E，设计“PayPal 渠道”） | 只在 `PAYPAL_ENVIRONMENT` = live / sandbox 时放行（`proxy.ts` 的 `paypalCspSources`）；脚本带 nonce 与 `data-csp-nonce`；模拟环境（mock）不加载任何 PayPal 脚本，批准页在弹窗打开、只接受同源 postMessage |
| Cloudflare Turnstile | https://challenges.cloudflare.com | 人机验证（只在后端要求挑战时加载） | 防盗卡测试（iteration-4 #302） | CSP 白名单；违规上报 |

禁止在支付路由加载：分析（GA4）、广告、客服聊天、A/B 测试、标签管理器等任何第三方脚本。

CSP 违规上报到 `POST /api/buyer/v1/csp-reports`，计数指标 `csp_violation_total`，告警规则在可观测性配置中维护。该路径精确豁免 CSRF（浏览器自动发送，不带令牌头；2026-11-13 前被拒为 403，指标恒为 0，iteration-5 #765）。

## 同意层与 GA4（迭代 4 切片 4）

- GA4 加载器（`frontend/buyer-web/src/components/consent/analytics-loader.tsx`）与 proxy 共用 `src/lib/routes.ts` 的 `PAYMENT_ROUTES`：在支付路由上永不注入 gtag；若 gtag 已在站内其他页面加载、再经客户端导航进入支付路由，整页重新加载，保证支付页文档里没有分析脚本且拿到严格 CSP。
- 支付路由上产生的埋点（add_payment_info、purchase）只写入 sessionStorage 队列，离开支付路由、分析脚本加载后再补发（`src/lib/analytics.ts`）。
- 同意层本身是自有代码（'self' + nonce），不引入第三方 CMP 脚本。
- E2E `e2e/compliance.spec.ts`“结算页即使已同意分析也不加载 gtag”与单测 `consent.test.tsx` 守护以上行为。
