import { request, newIdempotencyKey, type BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { clientTypeHeader } from "./device";
import { codeText, type Translator } from "@/i18n/types";

type S = BuyerComponents["schemas"];
export type PageView = S["PageView"];
export type PageComponent = S["Component"];
export type ComponentAction = S["ComponentAction"];
export type PageMessage = S["PageMessage"];
export type SubmitResponse = S["SubmitResponse"];
export type SubmitResultResponse = S["SubmitResultResponse"];
export type OrderPage = S["OrderPageResponse"];
export type OrderCard = S["OrderCardResponse"];
export type OrderDetail = S["OrderDetailResponse"];
export type PickupInfo = S["PickupInfoResponse"];
export type InstantInfo = S["InstantInfoResponse"];
export type InstantRider = S["InstantRiderResponse"];
export type PickupCode = S["PickupCodeResponse"];
export type ScannedPickup = S["ScannedPickupResponse"];
export type PaymentResult = S["PaymentResultResponse"];
export type SpecOptions = S["SpecOptionsResponse"];
export type TradeMoney = S["TradeMoney"];
export type AddressChangePreview = S["AddressChangePreviewResponse"];
export type AddressChangeResult = S["AddressChangeResponse"];
export type RebuyResult = S["RebuyResponse"];
export type DeletedParentOrder = S["DeletedParentOrderResponse"];
export type Receipt = S["ReceiptResponse"];
export type PriceEstimate = S["PriceEstimateResponse"];
export type SubtotalEstimate = S["SubtotalEstimateResponse"];
export type DeliveryEstimate = S["DeliveryEstimateResponse"];
export type ShippingEstimate = S["ShippingEstimateResponse"];
export type PurchaseLimit = S["LimitResponse"];

/** 中国站运费试算的一项（offerId 与数量都是字符串）。 */
export interface ShippingEstimateItem {
  offerId: string;
  quantity: string;
}

/** 购物车或结算页的一个操作（type 与后端 CartAction / CheckoutAction 的判别值一致；id 与数量为字符串）。 */
export type Action = { type: string } & Record<string, unknown>;

/** 组件数据里的金额：{amount, currency}。 */
export interface MoneyData {
  amount: string;
  currency: string;
}

const BUYER = "/api/buyer/v1";

/** 交易接口（浏览器直接调用同域 /api/buyer，带会话 Cookie 与 XSRF 头；游客购物车令牌在 HttpOnly Cookie 中）。 */
/**
 * 支付结果页地址。actionFailed：银行验证（3DS）这一步报错或被取消时带固定标记 action=failed（review 2026-12-19 U-02），
 * 结果页据此立即提示并给出重新支付入口；Stripe 的原始错误文案不进地址栏。
 */
export function paymentResultHref(parent: string, actionFailed = false): string {
  return `/checkout/result?parent=${encodeURIComponent(parent)}${actionFailed ? "&action=failed" : ""}`;
}

/** 付款成功后的订单详情地址：带 paid=1，详情页顶部显示“付款成功”（cn-#140）。 */
export function paidOrderHref(orderNo: string): string {
  return `/orders/${encodeURIComponent(orderNo)}?paid=1`;
}

export const tradeApi = {
  cart: () => request<PageView>(`${BUYER}/cart`),
  cartCount: () => request<{ count: number }>(`${BUYER}/cart/count`),
  /** 加购会合并数量：带 Idempotency-Key，网络重试不重复加量。 */
  addToCart: (
    offerId: string,
    quantity: string,
    idempotencyKey: string = newIdempotencyKey(),
    serviceOfferIds: string[] = [],
    extAttrs: Record<string, string> = {},
  ) =>
    request<PageView>(`${BUYER}/cart/items`, {
      method: "POST",
      body: {
        offerId,
        quantity,
        ...(serviceOfferIds.length > 0 ? { serviceOfferIds } : {}),
        ...(Object.keys(extAttrs).length > 0 ? { extAttrs } : {}),
      },
      idempotencyKey,
    }),
  cartActions: (expectVersion: number, requestSeq: number, actions: Action[]) =>
    request<PageView>(`${BUYER}/cart/actions`, { method: "POST", body: { expectVersion, requestSeq, actions } }),
  specOptions: (lineKey: string) => request<SpecOptions>(`${BUYER}/cart/lines/${encodeURIComponent(lineKey)}/spec-options`),
  createFromCart: (cartItemIds: string[]) =>
    request<PageView>(`${BUYER}/checkout/sessions`, { method: "POST", body: { source: "FROM_CART", cartItemIds } }),
  buyNow: (offerId: string, quantity: string, serviceOfferIds: string[] = [], extAttrs: Record<string, string> = {}) =>
    request<PageView>(`${BUYER}/checkout/sessions`, {
      method: "POST",
      body: {
        source: "BUY_NOW",
        buyNowLines: [
          {
            offerId,
            quantity,
            ...(serviceOfferIds.length > 0 ? { serviceOfferIds } : {}),
            ...(Object.keys(extAttrs).length > 0 ? { extAttrs } : {}),
          },
        ],
      },
    }),
  session: (sid: string) => request<PageView>(`${BUYER}/checkout/sessions/${encodeURIComponent(sid)}`),
  checkoutActions: (sid: string, expectVersion: number, requestSeq: number, actions: Action[]) =>
    request<PageView>(`${BUYER}/checkout/sessions/${encodeURIComponent(sid)}/actions`, {
      method: "POST",
      body: { expectVersion, requestSeq, actions },
    }),
  submit: (
    sid: string,
    body: {
      expectVersion: number;
      submitToken: string;
      expectedPayAmount: MoneyData;
      /** 零元单（应付为 0，变更 iteration-5 #781）不传：服务端内部记“无需支付” */
      paymentMethod?: { methodType: string; confirmationRef?: string; savedMethodId?: string; savePaymentMethod?: boolean };
      /** 风控要求人机验证时的 Turnstile 令牌（设计变更 iteration-4 #300） */
      captchaToken?: string; acceptedTermsVersions?: string[]
    },
  ) =>
    request<SubmitResponse>(`${BUYER}/checkout/sessions/${encodeURIComponent(sid)}/submit`, {
      method: "POST",
      body,
      // 发起端：手机浏览器 h5（支付宝手机网站支付，cn-#44）
      headers: clientTypeHeader(),
    }),
  submitResult: (token: string) => request<SubmitResultResponse>(`${BUYER}/checkout/submit-results/${encodeURIComponent(token)}`),
  orders: (tab: string, page = 1) => request<OrderPage>(`${BUYER}/orders?tab=${tab}&page=${page}&size=${ORDER_PAGE_SIZE}`),
  order: (orderNo: string) => request<OrderDetail>(`${BUYER}/orders/${encodeURIComponent(orderNo)}`),
  cancel: (orderNo: string) => request<void>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/cancel`, { method: "POST", body: {} }),
  /** 待付款父单重新支付：传确认令牌（新卡），或传 paymentMethod 对象（已保存的卡，见 saved-payment-methods.paymentMethodBody）。 */
  /** 零元单（应付为 0，变更 iteration-5 #781）不传支付方式：服务端内部记“无需支付”。 */
  pay: (parentOrderNo: string, method: string | Record<string, unknown> | undefined) =>
    request<SubmitResponse>(`${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/pay`, {
      method: "POST",
      body: {
        paymentMethod:
          method === undefined ? undefined : typeof method === "string" ? { methodType: "CARD", confirmationRef: method } : method,
      },
      idempotencyKey: newIdempotencyKey(),
      headers: clientTypeHeader(),
    }),
  /** 付款后改收货地址试算（父单维度）。 */
  previewAddressChange: (parentOrderNo: string, addressId: string) =>
    request<AddressChangePreview>(
      `${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/address-change/preview?addressId=${encodeURIComponent(addressId)}`,
    ),
  /** 确认改地址：带试算返回的地址版本；Idempotency-Key 防重复提交。 */
  changeAddress: (
    parentOrderNo: string,
    addressId: string,
    expectedVersion: number,
    idempotencyKey: string = newIdempotencyKey(),
    challengeToken?: string,
  ) =>
    request<AddressChangeResult>(`${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/address-change`, {
      method: "POST",
      body: { addressId, expectedVersion, challengeToken },
      idempotencyKey,
    }),
  /** sync：服务端对等待买家操作的微信支付尝试先向渠道查一次（cn-#31；回调丢失时也能推进，其余支付方式不受影响）。 */
  paymentResult: (parentOrderNo: string, sync = false) =>
    request<PaymentResult>(
      `${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/payment-result${sync ? "?sync=true" : ""}`,
    ),
  /** 删除订单（iteration-5 #1057，只对买家隐藏、不能恢复）：详情页按子单。 */
  deleteOrder: (orderNo: string) =>
    request<void>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/delete`, { method: "POST", body: {} }),
  /** 列表卡片按父单删除：能删的子单一次删掉，还不能删的在 remainingOrderNos 返回。 */
  deleteParentOrder: (parentOrderNo: string) =>
    request<DeletedParentOrder>(`${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/delete`, { method: "POST", body: {} }),
  /** 再次购买：仍在售的商品按当前价加入购物车，返回加入数与未能加入的商品。 */
  /** 确认收货（中国站，C4-1a，cn-#40）：返回最新详情。 */
  /** 门店自提（cn-#144）：取货码、扫包裹标签查看与确认取走。 */
  pickupCode: (orderNo: string) => request<PickupCode>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/pickup-code`),
  orderRider: (orderNo: string) => request<InstantRider>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/rider`),
  scanPickup: (token: string) => request<ScannedPickup>(`${BUYER}/pickups/${encodeURIComponent(token)}`),
  confirmPickup: (token: string) => request<ScannedPickup>(`${BUYER}/pickups/${encodeURIComponent(token)}/confirm`, { method: "POST", body: {} }),
  confirmReceipt: (orderNo: string) =>
    request<OrderDetail>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/confirm-receipt`, { method: "POST", body: {} }),
  rebuy: (orderNo: string) =>
    request<RebuyResult>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/rebuy`, { method: "POST", body: {} }),
  /** 再次购买直接结算（REORDER 来源）。 */
  reorder: (orderNo: string) =>
    request<PageView>(`${BUYER}/checkout/sessions`, { method: "POST", body: { source: "REORDER", reorderNo: orderNo } }),
  /** 收据（父单维度，付款后可用）。 */
  receipt: (parentOrderNo: string) =>
    request<Receipt>(`${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/receipt`),
  /** 详情页预估到手价（无有效价时 204 → null）。 */
  priceEstimate: (offerId: string) =>
    request<PriceEstimate | undefined>(`${BUYER}/offers/${encodeURIComponent(offerId)}/price-estimate`),
  /** 购买区小计（变更 iteration-5 #691）：后端 CART 计价，前端不做金额运算。 */
  subtotalEstimate: (offerId: string, quantity: number) =>
    request<SubtotalEstimate>(
      `${BUYER}/offers/${encodeURIComponent(offerId)}/subtotal-estimate?quantity=${encodeURIComponent(String(quantity))}`,
    ),
  /** 详情页按邮编预计送达。 */
  deliveryEstimate: (offerId: string, zip: string, quantity = 1) =>
    request<DeliveryEstimate>(
      `${BUYER}/offers/${encodeURIComponent(offerId)}/delivery-estimate?zip=${encodeURIComponent(zip)}&quantity=${quantity}`,
    ),
  /** 中国站按收货省份试算运费与预计送达（cn-#99）；同一卖家的多件商品合并计一次运费。 */
  shippingEstimate: (regionCode: string, items: ShippingEstimateItem[]) =>
    request<ShippingEstimate>(
      `${BUYER}/offers/shipping-estimate?regionCode=${encodeURIComponent(regionCode)}&${items.map((i) => `items=${encodeURIComponent(`${i.offerId}:${i.quantity}`)}`).join("&")}`,
    ),
  /** 本浏览器能用的支付方式（公开，游客可用；cn-#99）。 */
  sitePaymentMethods: () => request<string[]>(`${BUYER}/site/payment-methods`, { headers: clientTypeHeader() }),
  /** 限购展示：每人限购与还可买数量。 */
  purchaseLimits: (offerIds: string[]) =>
    request<PurchaseLimit[]>(`${BUYER}/purchase-limits?${offerIds.map((id) => `offerIds=${encodeURIComponent(id)}`).join("&")}`),
};

/** 按层级取子组件（父组件 id → 子组件 id 列表，有序）。 */
export function children(page: PageView, parent: string): PageComponent[] {
  const ids = page.hierarchy?.children?.[parent] ?? [];
  return ids.map((id) => page.components?.[id]).filter((c): c is PageComponent => c !== undefined);
}

export function findAction(c: PageComponent | undefined, type: string): ComponentAction | undefined {
  return c?.actions?.find((a) => a.type === type);
}

/** 组件操作 → 请求操作：type + fixedParams + 用户输入。 */
export function toAction(a: ComponentAction, input: Record<string, unknown> = {}): Action {
  return { type: a.type ?? "", ...(a.fixedParams ?? {}), ...input };
}

export function data<T = Record<string, unknown>>(c: PageComponent | undefined): T {
  return (c?.data ?? {}) as T;
}

/** 凑单提示（营销满减 / 包邮差额，文案已按页面语言解析）；promotionId 为字符串，旧报价没有。 */
export interface PromoHintData {
  kind?: string;
  text?: string;
  promotionId?: string | null;
}

/**
 * 凑单提示的“Shop qualifying items”链接：搜索按活动筛选（亚马逊同款做法，变更 iteration-5 #760）。
 * 缓存中的旧报价没有活动 id 时返回 undefined（不显示链接）。
 */
export function qualifyingItemsHref(hint: PromoHintData): string | undefined {
  const id = hint.promotionId;
  return id && /^\d+$/.test(id) ? `/search?${new URLSearchParams({ promotion: id })}` : undefined;
}

/** 消息按组件分组（componentId 为空的是页面级）。 */
export function messagesFor(page: PageView, componentId: string | null): PageMessage[] {
  return (page.messages ?? []).filter((m) => (m.componentId ?? null) === componentId);
}

/** 子单状态（交易 OrderStatus 的买家可见部分），按进度排序：分组时取进度最靠前的子单。 */
export const ORDER_STATUSES = ["WAIT_PAY", "WAIT_SHIP", "SHIPPED", "COMPLETED", "CLOSED"] as const;
export type OrderStatus = (typeof ORDER_STATUSES)[number];

/** 买家可见的状态标签在 lib.trade.status.{码}（买家端全局规范）。 */

/** 状态标签；后端新增的未知状态原样显示。 */
export function statusText(status: string, t: Translator<"lib.trade">): string {
  return codeText(t, "status", status);
}

/** 买家订单详情用到的可执行操作码（判定在后端 OrderActionPolicy，前端只按 enabled 展示）。 */
export type BuyerActionCode =
  | "PAY"
  | "CANCEL"
  | "CANCEL_AFTER_PAY"
  | "MODIFY_ADDRESS"
  | "REBUY"
  | "DOWNLOAD_RECEIPT"
  | "VIEW_CODE"
  /** 售后入口（变更 iteration-5 #1048），按商品行的动作编码后缀行号。 */
  | `APPLY_RETURN:${string}`
  | `VIEW_RETURN:${string}`
  | "REPORT_NOT_RECEIVED"
  /** 确认收货（中国站，C4-1a）：美国站不会下发。 */
  | "CONFIRM_RECEIPT"
  /** 删除订单：已完成或已取消、没有处理中的售后与拒付。 */
  | "DELETE";

/** 一次付款对买家是一张订单：子单卡片按父单分组，状态取进度最靠前的子单。 */
export function groupByParent(cards: OrderCard[]): { parentOrderNo: string; cards: OrderCard[]; status: string }[] {
  const order: readonly string[] = ORDER_STATUSES;
  const groups = new Map<string, OrderCard[]>();
  for (const c of cards) {
    const key = c.parentOrderNo ?? c.orderNo ?? "";
    groups.set(key, [...(groups.get(key) ?? []), c]);
  }
  return [...groups.entries()].map(([parentOrderNo, list]) => {
    const statuses = list.map((c) => c.status ?? "WAIT_PAY");
    const open = statuses.filter((s) => s !== "CLOSED");
    const status = open.length === 0 ? "CLOSED" : open.sort((a, b) => order.indexOf(a) - order.indexOf(b))[0];
    return { parentOrderNo, cards: list, status };
  });
}

/** 订单列表每页条数（按子单计，GET /orders 的 size）。 */
export const ORDER_PAGE_SIZE = 20;

/**
 * 订单列表“加载更多”：把下一页接到已加载的后面（按子单号去重——两次请求之间有新订单时，后一页会带回已显示过的子单）。
 * page / total 取新一页的；同一父单被分页切开时，接上后由 groupByParent 合回一张卡片。
 */
export function appendOrderPage(loaded: OrderPage, next: OrderPage): OrderPage {
  const seen = new Set((loaded.items ?? []).map((c) => c.orderNo));
  return { ...next, items: [...(loaded.items ?? []), ...(next.items ?? []).filter((c) => !seen.has(c.orderNo))] };
}

/** 还有没有更早的订单：按页码 × 每页条数与 total 比（不按已加载条数，去重后条数可能少于实际翻过的）；刚取回的一页为空时到底。 */
export function hasMoreOrders(page: OrderPage, lastPageEmpty = false): boolean {
  if (lastPageEmpty) return false;
  return (page.page ?? 1) * (page.size ?? ORDER_PAGE_SIZE) < (page.total ?? 0);
}

/** 买家选择的扩展属性的展示：plat.packing_slip = GIFT → “Packing slip: Gift”。 */
export function lineAttrText(attrs?: Record<string, string>): string {
  return Object.entries(attrs ?? {})
    .map(([code, value]) => {
      const name = (code.split(".").pop() ?? code).replace(/_/g, " ");
      const pretty = (t: string) => t.charAt(0).toUpperCase() + t.slice(1).toLowerCase();
      return `${pretty(name)}: ${pretty(value)}`;
    })
    .join(" · ");
}

/** 购物车变化的页内通知（变更 iteration-5 #690）：列表一键加购后页头件数角标立即刷新（不换页）。 */
export const CART_CHANGED_EVENT = "vs:cart-changed";

export function notifyCartChanged(): void {
  if (typeof window !== "undefined") window.dispatchEvent(new Event(CART_CHANGED_EVENT));
}

/** 应付金额是否为 0（"0.00"、"0" 等；零元单不收集支付方式，变更 iteration-5 #781）；未知金额不算。 */
export function isZeroAmount(amount: string | undefined): boolean {
  if (amount === undefined || amount === null || amount.trim() === "") return false;
  const n = Number(amount);
  return Number.isFinite(n) && n === 0;
}

/** 银行卡最低扣款（美分；Stripe 美元卡支付下限 $0.50，与服务端 CardMinimum 一致，变更 iteration-5 #782）。 */
export const CARD_MINIMUM_CENTS = 50;

/**
 * 各币种的卡支付下限（最小货币单位），与服务端 CardMinimum 的表一致；表里没有的币种（如人民币，中国站没有银行卡直付）不设下限
 * （中国站 cn-#29）。
 */
export const CARD_MINIMUM_MINOR: Readonly<Record<string, number>> = { USD: CARD_MINIMUM_CENTS };

/** 本站币种：一站一币种，随构建期语言（中国站 zh-CN 为人民币）。 */
export const SITE_CURRENCY = DEFAULT_LOCALE === "zh-CN" ? "CNY" : "USD";

/** 应付为正且低于本币种的银行卡最低扣款（美国站 $0.01–$0.49）：卡不可用，只能用 PayPal；未知金额、0 元与没有下限的币种不算。 */
export function belowCardMinimum(amount: string | null | undefined, currency: string = SITE_CURRENCY): boolean {
  if (amount === undefined || amount === null || amount.trim() === "") return false;
  const min = CARD_MINIMUM_MINOR[currency];
  if (min === undefined) return false;
  const n = Number(amount);
  if (!Number.isFinite(n)) return false;
  const minor = Math.round(n * 100);
  return minor > 0 && minor < min;
}

/**
 * 收银台是否不给卡（变更 iteration-5 #782）：金额在 $0.01–$0.49 且服务端路由没有给出 CARD。以金额区间为前提——未配置 Stripe 时
 * 选项里本来就没有 CARD，不能只凭选项判断；服务端若调整了路由下限并给出 CARD，则照常展示卡。
 */
export function cardUnavailable(
  amount: string | null | undefined,
  options: { method?: string }[] | null | undefined,
  currency: string = SITE_CURRENCY,
): boolean {
  return belowCardMinimum(amount, currency) && !(options ?? []).some((o) => o?.method === "CARD");
}
