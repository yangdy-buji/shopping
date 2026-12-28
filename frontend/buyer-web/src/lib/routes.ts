/**
 * 结算与支付路由：严格 CSP（proxy）、不加载任何分析 / 广告脚本（PCI DSS 4.0.1 SAQ A；docs/security/payment-page-scripts.md）。
 * proxy 与分析加载器共用这一份清单。
 */
export const PAYMENT_ROUTES = ["/checkout", "/pay"];

/** 地址栏带令牌的页面（邮件落地页、扫包裹标签的自助取件页）：不加载分析脚本，令牌不进 GA4 的 page_location（变更 iteration-5 #172）。 */
export const PRIVATE_TOKEN_ROUTES = ["/delay-response", "/reviews/opt-out", "/pickup"];

/** CDN 缓存 60 秒的页面（类目页；缓存键不含 Cookie）。proxy 设缓存头；来源归因在这些页面上不为“只是新访客”下发 yy_aid（平台 SPI K1 跟进）。 */
export const CDN_60S_ROUTES = ["/c"];
