import type { OrderDetail, PageView } from "./trade";

const usd = (amount: string) => ({ amount, currency: "USD" });

/** 购物车组件树样例（与 web-buyer CartPageAssembler 输出同形）。 */
export function cartPage(overrides: Partial<PageView> = {}): PageView {
  return {
    pageCode: "CART",
    version: 3,
    requestSeq: 0,
    components: {
      "shop:1": {
        id: "shop:1",
        type: "shopGroup",
        data: { sellerId: "1", shopName: "Yuanyuan Store", deliveryNote: null },
        actions: [
          { type: "SELECT_SHOP", fixedParams: { sellerId: "1", selected: false }, inputParams: {}, enabled: true },
          { type: "SET_FIELD", fixedParams: { path: "sellerAttrs.1.plat.delivery_note" }, inputParams: {}, enabled: true },
        ],
      },
      "line:101": {
        id: "line:101",
        type: "line",
        data: {
          lineKey: "101",
          cartItemId: "101",
          offerId: "7001",
          title: "Air Purifier",
          image: "https://img.test/7001.jpg",
          saleAttrs: ["White"],
          quantity: "2",
          currentPrice: usd("129.00"),
          lineAmount: usd("258.00"),
          addPrice: usd("139.00"),
          priceDropped: true,
          selected: true,
          maxPurchasable: "10",
        },
        actions: [
          { type: "UNSELECT", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true },
          { type: "CHANGE_QTY", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true },
          { type: "REMOVE", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true },
        ],
      },
      invalid: {
        id: "invalid",
        type: "invalidLines",
        data: { count: 1 },
        actions: [{ type: "CLEAR_INVALID", fixedParams: {}, inputParams: {}, enabled: true }],
      },
      "line:102": {
        id: "line:102",
        type: "line",
        data: { lineKey: "102", cartItemId: "102", offerId: "7101", title: "Old Filter", quantity: "1", invalidReason: "OUT_OF_STOCK" },
        actions: [{ type: "REMOVE", fixedParams: { lineKey: "102" }, inputParams: {}, enabled: true }],
      },
      "field:giftMessage": {
        id: "field:giftMessage",
        type: "fieldInput",
        data: { label: "Gift message", value: "" },
        actions: [{ type: "SET_FIELD", fixedParams: { path: "cartAttrs.plat.gift_message" }, inputParams: {}, enabled: true }],
      },
      summary: {
        id: "summary",
        type: "summary",
        data: {
          selectedCount: 1,
          itemAmount: usd("258.00"),
          estimatedSubtotal: usd("258.00"),
          saved: usd("20.00"),
          checkoutEnabled: true,
        },
        actions: [{ type: "SELECT_ALL", fixedParams: { selected: false }, inputParams: {}, enabled: true }],
      },
    },
    hierarchy: { root: "page", children: { page: ["shop:1", "invalid", "field:giftMessage", "summary"], "shop:1": ["line:101"], invalid: ["line:102"] } },
    messages: [{ level: "INFO", code: "QTY_CAPPED_STOCK", text: "Only 10 available.", componentId: "line:101" }],
    ...overrides,
  };
}

/** 结算页组件树样例（两组：多仓拆单）。 */
export function checkoutPage(overrides: Partial<PageView> = {}, submittable = true): PageView {
  return {
    pageCode: "CHECKOUT",
    sid: "sid-1",
    version: 2,
    requestSeq: 0,
    components: {
      address: {
        id: "address",
        type: "address",
        data: { addressId: "11", shipTo: { name: "Ann Buyer", line1: "1 Main St", city: "Austin", state: "TX", zip: "73301" } },
        actions: [{ type: "SET_ADDRESS", fixedParams: {}, inputParams: {}, enabled: true }],
      },
      "group:G1": {
        id: "group:G1",
        type: "shopGroup",
        data: { groupKey: "G1", shopName: "Yuanyuan Store", deliveryBy: "PLATFORM", warehouseDisplayName: "Ships from CA" },
        actions: [],
      },
      "line:L1": {
        id: "line:L1",
        type: "line",
        data: { lineKey: "L1", title: "Air Purifier", image: "https://img.test/1.jpg", saleAttrs: ["White"], quantity: "1", unitPrice: usd("129.00"), payAmount: usd("138.35"), maxPurchasable: "5" },
        actions: [
          { type: "CHANGE_QTY", fixedParams: { lineKey: "L1" }, inputParams: {}, enabled: true },
          { type: "REMOVE_LINE", fixedParams: { lineKey: "L1" }, inputParams: {}, enabled: true },
        ],
      },
      "shipping:G1": {
        id: "shipping:G1",
        type: "shipping",
        data: { options: ["STANDARD", "EXPEDITED"], method: "STANDARD", freight: usd("5.99"), estimate: { earliest: "2026-11-05", latest: "2026-11-07" } },
        actions: [{ type: "SET_SHIPPING", fixedParams: { groupKey: "G1" }, inputParams: {}, enabled: true }],
      },
      "note:G1": {
        id: "note:G1",
        type: "fieldInput",
        data: { label: "Delivery note" },
        actions: [{ type: "SET_FIELD", fixedParams: { path: "groupAttrs.G1.plat.delivery_note" }, inputParams: {}, enabled: true }],
      },
      "group:G2": {
        id: "group:G2",
        type: "shopGroup",
        data: { groupKey: "G2", shopName: "Yuanyuan Store", deliveryBy: "SELLER", warehouseDisplayName: "Ships from NJ" },
        actions: [],
      },
      "line:L2": {
        id: "line:L2",
        type: "line",
        data: { lineKey: "L2", title: "HEPA Filter", quantity: "1", unitPrice: usd("19.99"), payAmount: usd("21.44") },
        actions: [{ type: "REMOVE_LINE", fixedParams: { lineKey: "L2" }, inputParams: {}, enabled: false, disabledReason: "At least one item is required." }],
      },
      coupon: {
        id: "coupon",
        type: "coupon",
        data: { mode: "AUTO", options: [{ couponId: "3", name: "$5 off", discount: usd("5.00"), selected: true, usable: true }] },
        actions: [
          { type: "SET_COUPON_MODE", fixedParams: {}, inputParams: {}, enabled: true },
          { type: "REMOVE_COUPON", fixedParams: { couponId: "3" }, inputParams: {}, enabled: true },
        ],
      },
      promoCode: {
        id: "promoCode",
        type: "promoCode",
        data: { codes: [{ code: "SAVE5", valid: false, message: "This code isn't valid." }] },
        actions: [
          { type: "APPLY_PROMO_CODE", fixedParams: {}, inputParams: {}, enabled: true },
          { type: "REMOVE_PROMO_CODE", fixedParams: { code: "SAVE5" }, inputParams: {}, enabled: true },
        ],
      },
      giftOptions: {
        id: "giftOptions",
        type: "fieldInput",
        data: { label: "This is a gift" },
        actions: [
          { type: "SET_FIELD", fixedParams: { path: "orderAttrs.plat.gift_order" }, inputParams: {}, enabled: true },
          { type: "SET_FIELD", fixedParams: { path: "orderAttrs.plat.gift_message" }, inputParams: {}, enabled: true },
        ],
      },
      summary: {
        id: "summary",
        type: "summary",
        data: {
          itemAmount: usd("148.99"),
          orderPromo: usd("0.00"),
          coupon: usd("5.00"),
          freight: usd("5.99"),
          shippingDiscount: usd("0.00"),
          tax: usd("11.23"),
          regulatoryFee: usd("0.27"),
          payAmount: usd("166.48"),
        },
        actions: [],
      },
      submitBar: {
        id: "submitBar",
        type: "submitBar",
        data: { payAmount: usd("166.48"), orderCount: 2, submittable, submitToken: "tok-1", blockReason: submittable ? null : "Limit 2 per customer." },
        actions: [],
      },
    },
    hierarchy: {
      root: "page",
      children: {
        page: ["address", "group:G1", "group:G2", "promoCode", "giftOptions", "summary", "submitBar"],
        "group:G1": ["line:L1", "shipping:G1", "note:G1"],
        "group:G2": ["line:L2"],
      },
    },
    messages: [{ level: "INFO", code: "FREIGHT_CHANGED", text: "Shipping +$9.00", componentId: undefined }],
    ...overrides,
  };
}

export function orderDetail(overrides: Partial<OrderDetail> = {}): OrderDetail {
  return {
    orderNo: "S1",
    parentOrderNo: "P1",
    status: "WAIT_PAY",
    statusText: "Payment pending",
    subText: "Complete payment by the deadline or the order will be canceled.",
    timeline: [{ label: "Ordered", at: "2026-11-01T10:00:00Z" }],
    receiver: { name: "Ann Buyer", line1: "1 Main St", city: "Austin", state: "TX", zip: "73301" },
    lines: [{ itemId: "9", itemType: "GOODS", title: "Air Purifier", saleAttrs: ["White"], quantity: "1", itemAmount: usd("129.00"), payAmount: usd("138.35") }],
    price: { itemAmount: usd("129.00"), freight: usd("5.99"), tax: usd("9.35"), regulatoryFee: usd("0.27"), payAmount: usd("144.61") },
    paymentMethodBrief: "Visa •••• 4242",
    actions: [
      { code: "CANCEL", enabled: true },
      { code: "PAY", enabled: true },
    ],
    ...overrides,
  };
}
