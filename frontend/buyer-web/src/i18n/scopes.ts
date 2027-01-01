/**
 * 文案按路由下发（买家端前端架构 §9 性能：每页只把客户端组件用得到的命名空间放进 HTML）。
 * GLOBAL：根布局的页头、页脚、同意层等；ROUTE_NAMESPACES：各路由目录（app/{目录}）的客户端组件另外需要的命名空间，
 * 由该目录的 layout.tsx（首页由 page.tsx）经 ScopedMessages 下发。服务端组件不受限制（直接读全部文案）。
 * 新增客户端组件或在客户端组件里用新的命名空间时须登记在这里；i18n.test.ts 按 import 关系校验，漏登记会失败。
 */
export const GLOBAL_NAMESPACES = ["account.accountNav", "account.inboxBadge", "account.passkeyPrompt", "catalog.searchBox", "challenge.challenge", "common", "consent.consentProvider", "site.deliveryZip", "site.headerActions", "site.mobileTabBar", "catalog.cardFavorite", "catalog.cardQuickAdd", "ui.spinner", "ui.states"] as const;

export const ROUTE_NAMESPACES = {
  home: ["assets.assetCard", "assets.recentViews"],
  account: ["account.accountOverview", "account.addressBook", "account.closeAccount", "account.emailChange", "account.messageCenter", "account.notificationPreferences", "account.passkeys", "account.paymentMethods", "account.phoneAuth", "account.profile", "account.revokeDevice", "account.socialIdentities", "assets.assetCard", "assets.savedItems", "cs.cases", "cs.complaintForm", "lib.cs", "lib.paymentMethods", "lib.promotion", "lib.recall", "lib.reviews", "lib.services", "lib.vouchers", "promotion.coupons", "recall.recallViews", "review.myReviews", "review.productReviews", "services.services", "trade.invoices", "trade.parts", "vouchers.vouchers"],
  cart: ["trade.cartView", "trade.lineAttrEditor", "trade.parts", "trade.shippingEstimate"],
  checkout: ["account.addressBook", "lib.paymentMethods", "lib.services", "services.services", "trade.cartView", "trade.checkoutView", "trade.couponSection", "trade.fulfillMode", "trade.lineAttrEditor", "trade.methodTabs", "trade.parts", "trade.paymentForm", "trade.paymentResultView", "trade.paypalButton", "trade.savedPaymentMethods", "trade.sourceSurvey", "trade.storePlace", "trade.wechatPay", "trade.alipay", "trade.shippingEstimate"],
  contact: ["cs.guestContactForm"],
  coupons: ["lib.promotion", "promotion.coupons"],
  "delay-response": ["trade.delayNoticeCard", "trade.delayResponse"],
  login: ["account.loginForm", "account.phoneAuth"],
  orders: ["aftersale.requestViews", "lib.aftersale", "lib.paymentMethods", "lib.services", "lib.tracking", "lib.trade", "lib.vouchers", "trade.addressChange", "trade.delayNoticeCard", "trade.invoices", "trade.methodTabs", "trade.ordersView", "trade.parts", "trade.pickup", "trade.instantPanel", "trade.paymentForm", "trade.paypalButton", "trade.receiptView", "trade.savedPaymentMethods", "trade.sourceSurvey", "trade.storePlace", "trade.trackingView", "trade.wechatPay", "trade.alipay", "vouchers.vouchers"],
  p: ["assets.assetCard", "assets.productAssetButtons", "assets.recentViews", "lib.promotion", "lib.reviews", "lib.services", "product.addToCart", "product.buyBoxEstimates", "product.productGallery", "promotion.coupons", "review.productReviews", "services.services", "trade.lineAttrEditor", "trade.parts", "trade.shippingEstimate"],
  pay: ["lib.aftersale", "lib.paymentMethods", "lib.services", "lib.tracking", "lib.trade", "lib.vouchers", "trade.addressChange", "trade.delayNoticeCard", "trade.invoices", "trade.methodTabs", "trade.ordersView", "trade.parts", "trade.pickup", "trade.instantPanel", "trade.paymentForm", "trade.paypalButton", "trade.savedPaymentMethods", "trade.sourceSurvey", "trade.storePlace", "trade.trackingView", "trade.wechatPay", "trade.alipay", "vouchers.vouchers"],
  pickup: ["trade.pickup", "trade.storePlace"],
  promotions: ["promotion.promotionDetail"],
  "privacy-choices": ["legal.privacyChoices", "lib.privacy"],
  recalls: ["lib.recall", "recall.recallViews"],
  report: ["cs.reportForm", "lib.cs"],
  returns: ["aftersale.redeliveryChoice", "aftersale.returnsViews", "lib.aftersale", "lib.paymentMethods", "trade.parts"],
  reviews: ["review.optOut"],
  unsubscribe: ["account.unsubscribe"],
} as const satisfies Record<string, readonly string[]>;

export type ScopedRoute = keyof typeof ROUTE_NAMESPACES;
