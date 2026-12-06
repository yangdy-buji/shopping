import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { checkoutPage } from "@/lib/trade.fixture";
import { belowCardMinimum, cardUnavailable, type PageView } from "@/lib/trade";
import type { PaymentOption } from "@/lib/paypal";
import { CheckoutView } from "./checkout-view";
import { RepayView } from "./orders-view";

/**
 * 银行卡最低扣款 $0.50（变更 iteration-5 #782）：应付 $0.01–$0.49 时支付区显示说明代替卡表单、只给 PayPal；PayPal 也不可用时说明并禁用付款。
 * 金额不变；服务端以自己的金额为准（选卡会被拒绝 PAY_AMOUNT_BELOW_CARD_MINIMUM）。
 */

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children }: { children: React.ReactNode }) => <div data-testid="stripe-elements">{children}</div>,
  PaymentElement: () => <div data-testid="payment-element" />,
  useStripe: () => ({}),
  useElements: () => ({}),
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};
const usd = (amount: string) => ({ amount, currency: "USD" });

const MOCK_ORIGIN = "http://localhost:12113";
const PAYPAL: PaymentOption = { method: "PAYPAL", provider: "paypal", clientConfig: { clientId: "mock_paypal_client_dev", environment: "mock" } };
const CARD: PaymentOption = { method: "CARD", provider: "stripe", clientConfig: {} };

const CARD_MINIMUM = "Card payments need an order total of at least $0.50. Please pay with PayPal.";
const NO_PAYPAL = "Card payments need an order total of at least $0.50, and PayPal isn't available right now. Add more items to pay by card.";

/** 券抵扣后只剩 $0.30。 */
function centsPage(amount = "0.30"): PageView {
  const page = checkoutPage();
  const components = { ...page.components };
  components.summary = {
    ...components.summary,
    data: { itemAmount: usd("10.00"), coupon: usd("9.70"), freight: usd("0.00"), tax: usd("0.00"), payAmount: usd(amount) },
  };
  components.submitBar = { ...components.submitBar, data: { payAmount: usd(amount), orderCount: 1, submittable: true, submitToken: "tok-c" } };
  return { ...page, components };
}

function checkoutRoutes(options: PaymentOption[], page = centsPage()): Route[] {
  return [
    { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
    { path: "/api/buyer/v1/addresses", body: [] },
    { path: "/api/buyer/v1/payment-methods", body: [] },
    { path: "/api/buyer/v1/payment-methods/options", body: options },
    { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page },
    { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P1", paymentStatus: "SUCCEEDED" } },
    {
      method: "POST",
      path: "/api/buyer/v1/checkout/sessions/sid-1/paypal-order",
      body: { provider: "paypal", orderId: "ORDERC", approveUrl: `${MOCK_ORIGIN}/checkoutnow?token=ORDERC` },
    },
  ];
}

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_123");
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("belowCardMinimum / cardUnavailable", () => {
  it("只有 $0.01–$0.49 算低于卡下限；服务端给了 CARD 时照常用卡", () => {
    expect(belowCardMinimum("0.01")).toBe(true);
    expect(belowCardMinimum("0.49")).toBe(true);
    expect(belowCardMinimum("0.50")).toBe(false);
    expect(belowCardMinimum("0.00")).toBe(false);
    expect(belowCardMinimum("12.00")).toBe(false);
    expect(belowCardMinimum(undefined)).toBe(false);
    expect(belowCardMinimum("")).toBe(false);
    expect(cardUnavailable("0.30", [PAYPAL])).toBe(true);
    expect(cardUnavailable("0.30", null)).toBe(true);
    expect(cardUnavailable("0.30", [CARD, PAYPAL])).toBe(false);
    // 未配置 Stripe 时选项里本来没有 CARD：金额正常不算卡不可用
    expect(cardUnavailable("12.00", [PAYPAL])).toBe(false);
  });
});

describe("结算页应付低于 $0.50", () => {
  it("显示说明、不显示卡表单与切换，只给 PayPal 并带订单号提交", async () => {
    serve(...checkoutRoutes([PAYPAL]));
    const popup = { closed: false, close: vi.fn(), location: { href: "" } };
    vi.stubGlobal("open", vi.fn(() => popup));
    render(<CheckoutView sid="sid-1" />);
    const button = await screen.findByTestId("paypal-button");
    expect(screen.getByTestId("card-minimum").textContent).toBe(CARD_MINIMUM);
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
    expect(screen.queryByTestId("pay-with")).toBeNull();
    expect(screen.queryByRole("button", { name: /^Pay(?:$| \$)/ })).toBeNull();
    expect(calls.find((c) => c.path.includes("/payment-methods/options"))?.path).toContain("amount=0.30");
    fireEvent.click(button);
    await waitFor(() => expect(popup.location.href).toContain("ORDERC"));
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "approved", orderID: "ORDERC" } }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1"));
    const submit = calls.find((c) => c.path.endsWith("/submit"));
    expect(submit?.body?.paymentMethod).toEqual({ methodType: "PAYPAL", confirmationRef: "ORDERC" });
    expect(submit?.body?.expectedPayAmount).toEqual(usd("0.30"));
  });

  it("PayPal 也不可用：说明无法付款，付款按钮禁用、不提交", async () => {
    serve(...checkoutRoutes([]));
    render(<CheckoutView sid="sid-1" />);
    await waitFor(() => expect(screen.getByTestId("card-minimum").textContent).toBe(NO_PAYPAL));
    const pay = screen.getByRole("button", { name: /^Pay(?:$| \$)/ });
    expect(pay.hasAttribute("disabled")).toBe(true);
    fireEvent.click(pay);
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
    expect(screen.queryByTestId("paypal-button")).toBeNull();
    expect(calls.find((c) => c.path.endsWith("/submit"))).toBeUndefined();
  });

  it("应付 $0.50 照常显示卡表单与 PayPal 切换", async () => {
    serve(...checkoutRoutes([CARD, PAYPAL], centsPage("0.50")));
    render(<CheckoutView sid="sid-1" />);
    await screen.findByLabelText("PayPal");
    expect(screen.queryByTestId("card-minimum")).toBeNull();
    expect(screen.getByTestId("stripe-elements")).toBeTruthy();
    expect(screen.getByRole("button", { name: /^Pay(?:$| \$)/ })).toBeTruthy();
  });
});

describe("重新支付应付低于 $0.50", () => {
  it("只给 PayPal 并显示说明", async () => {
    serve(
      { path: "/api/buyer/v1/orders/parents/P2/payment-result", body: { status: "FAILED", payAmount: usd("0.25") } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: [PAYPAL] },
    );
    render(<RepayView parent="P2" />);
    expect(await screen.findByTestId("paypal-button")).toBeTruthy();
    expect(screen.getByTestId("card-minimum").textContent).toBe(CARD_MINIMUM);
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
    expect(screen.queryByTestId("pay-with")).toBeNull();
  });

  it("PayPal 不可用：说明并禁用付款", async () => {
    serve(
      { path: "/api/buyer/v1/orders/parents/P3/payment-result", body: { status: "FAILED", payAmount: usd("0.25") } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: [] },
    );
    render(<RepayView parent="P3" />);
    await waitFor(() => expect(screen.getByTestId("card-minimum").textContent).toBe(NO_PAYPAL));
    expect(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }).hasAttribute("disabled")).toBe(true);
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
  });
});

describe("卡支付下限按币种（中国站 cn-#29）", () => {
  it("人民币没有卡类下限，美元仍是 0.50", () => {
    expect(belowCardMinimum("0.30", "CNY")).toBe(false);
    expect(cardUnavailable("0.30", [], "CNY")).toBe(false);
    expect(belowCardMinimum("0.30", "USD")).toBe(true);
    expect(belowCardMinimum("0.30")).toBe(true);
  });
});
