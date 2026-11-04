/**
 * 结算与支付路由：严格 CSP（proxy）、不加载任何分析 / 广告脚本（PCI DSS 4.0.1 SAQ A；docs/security/payment-page-scripts.md）。
 * proxy 与分析加载器共用这一份清单。
 */
export const PAYMENT_ROUTES = ["/checkout", "/pay"];

/** 地址栏带签名令牌的邮件落地页：不加载分析脚本，令牌不进 GA4 的 page_location（变更 iteration-5 #172）。 */
export const PRIVATE_TOKEN_ROUTES = ["/delay-response", "/reviews/opt-out"];
