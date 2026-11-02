/**
 * 结算与支付路由：严格 CSP（proxy）、不加载任何分析 / 广告脚本（PCI DSS 4.0.1 SAQ A；docs/security/payment-page-scripts.md）。
 * proxy 与分析加载器共用这一份清单。
 */
export const PAYMENT_ROUTES = ["/checkout", "/pay"];
