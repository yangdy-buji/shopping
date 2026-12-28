import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { checkoutPage } from "@/lib/trade.fixture";
import { isZeroAmount, type PageView } from "@/lib/trade";
import { CheckoutView } from "./checkout-view";
import { RepayView } from "./orders-view";
import { PaymentResultView } from "./payment-result-view";

/** 零元单（变更 iteration-5 #781）：应付为 0 时不收集支付方式、按钮为 Place order、提交不带 paymentMethod，成功后进入同一结果页。 */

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

/** 补偿券抵扣全部商品、免运费、税 0：应付 0.00。 */
function zeroPage(): PageView {
  const page = checkoutPage();
  const components = { ...page.components };
  components.summary = {
    ...components.summary,
    data: {
      itemAmount: usd("40.00"),
      coupon: usd("40.00"),
      freight: usd("0.00"),
      tax: usd("0.00"),
      payAmount: usd("0.00"),
    },
  };
  components.submitBar = { ...components.submitBar, data: { payAmount: usd("0.00"), orderCount: 1, submittable: true, submitToken: "tok-0" } };
  return { ...page, components };
}

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "");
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

describe("isZeroAmount", () => {
  it("只有确定为 0 的金额才算", () => {
    expect(isZeroAmount("0.00")).toBe(true);
    expect(isZeroAmount("0")).toBe(true);
    expect(isZeroAmount("0.01")).toBe(false);
    expect(isZeroAmount("")).toBe(false);
    expect(isZeroAmount(undefined)).toBe(false);
  });
});

describe("结算页零元单", () => {
  it("到店自提：没勾选“逾期不退款”时提示并不提交，勾选后带条款版本提交", async () => {
    const page = zeroPage();
    page.components = { ...page.components, fulfillMode: { id: "fulfillMode", type: "fulfillMode", data: { mode: "PICKUP", pickupAvailable: true, requiredTerms: ["PICKUP_NO_REFUND_V2"] }, actions: [] } };
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P0", paymentStatus: "SUCCEEDED" } },
    );
    render(<CheckoutView sid="sid-1" />);
    const button = await screen.findByRole("button", { name: "Place order" });
    fireEvent.click(button);
    expect(screen.getByText("Tick the box above before you pay.")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/submit"))).toBe(false);
    fireEvent.click(screen.getByRole("checkbox", { name: /not picked up in time/ }));
    expect(screen.queryByText("Tick the box above before you pay.")).toBeNull();
    fireEvent.click(button);
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/submit"))?.body).toMatchObject({ acceptedTermsVersions: ["PICKUP_NO_REFUND_V2"] }));
  });

  it("不显示卡与 PayPal、按钮 Place order、提交不带支付方式并进入结果页", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: zeroPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P0", paymentStatus: "SUCCEEDED" } },
    );
    render(<CheckoutView sid="sid-1" />);
    // 未配置 Stripe 可发布密钥也能下零元单
    const button = await screen.findByRole("button", { name: "Place order" });
    expect(screen.getByTestId("no-payment-needed").textContent).toBe("No payment needed — your coupon covers this order.");
    expect(screen.queryByRole("button", { name: /^Pay(?:$| \$)/ })).toBeNull();
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
    expect(screen.queryByTestId("payment-unconfigured")).toBeNull();
    expect(screen.queryByTestId("pay-with")).toBeNull();
    expect(calls.some((c) => c.path.includes("/payment-methods/options"))).toBe(false);
    fireEvent.click(button);
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P0"));
    const submit = calls.find((c) => c.path.endsWith("/submit"));
    expect(submit?.body?.paymentMethod).toBeUndefined();
    expect(submit?.body?.submitToken).toBe("tok-0");
    expect(submit?.body?.expectedPayAmount).toEqual(usd("0.00"));
  });
});

describe("重新支付零元单", () => {
  it("不收集支付方式，/pay 不带 paymentMethod", async () => {
    serve(
      { path: "/api/buyer/v1/orders/parents/P0/payment-result", body: { status: "FAILED", payAmount: usd("0.00") } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P0/pay", body: { parentOrderNo: "P0", paymentStatus: "SUCCEEDED" } },
    );
    render(<RepayView parent="P0" />);
    fireEvent.click(await screen.findByRole("button", { name: "Place order" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P0"));
    expect(screen.queryByTestId("stripe-elements")).toBeNull();
    const pay = calls.find((c) => c.method === "POST" && c.path.endsWith("/pay"));
    expect(pay?.body).toEqual({});
  });
});

describe("结果页零元单", () => {
  it("订单推进中（支付已记无需支付）显示正在下单而不是确认付款", async () => {
    serve({
      path: "/api/buyer/v1/orders/parents/P0/payment-result",
      body: { status: "PROCESSING", parentOrderNo: "P0", payAmount: usd("0.00"), orders: [] },
    });
    render(<PaymentResultView parent="P0" />);
    expect(await screen.findByText("We're placing your order")).toBeTruthy();
  });
});
