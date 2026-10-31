# 支付页脚本清单（PCI DSS 4.0.1 6.4.3）

依据：买家端前端架构 §5。结算与支付路由（`/checkout`、`/pay`）只允许加载下列脚本，变更需评审并更新本清单与 `frontend/buyer-web/src/proxy.ts` 中的 CSP。

| 脚本 | 来源 | 用途 | 授权理由 | 完整性保障 |
| --- | --- | --- | --- | --- |
| Next.js 框架与应用脚本 | 'self'（带每次请求的 nonce） | 页面渲染 | 自有代码 | CI 构建产物；CSP nonce |
| Stripe.js / Payment Element | https://js.stripe.com | 卡信息输入（iframe，保持 SAQ A） | 支付必需 | Stripe 官方域名；CSP 白名单；违规上报 |

禁止在支付路由加载：分析（GA4）、广告、客服聊天、A/B 测试、标签管理器等任何第三方脚本。

CSP 违规上报到 `POST /api/buyer/v1/csp-reports`，计数指标 `csp_violation_total`，告警规则在可观测性配置中维护。
