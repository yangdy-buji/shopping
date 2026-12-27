import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PaymentOption } from "@/lib/paypal";
import { checkoutPage } from "@/lib/trade.fixture";
import { CheckoutView } from "./checkout-view";
import { RepayView } from "./orders-view";
import { alipayMethodBody, alipayOffered, browser, redirectOf } from "./alipay";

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

/** 中国站收银台选项：微信支付与支付宝，没有卡。 */
const CN_OPTIONS: PaymentOption[] = [
  { method: "WECHAT_PAY", provider: "wechatpay", clientConfig: {} },
  { method: "ALIPAY", provider: "alipay", clientConfig: {} },
];
/** 两种都可用时支付宝排在微信支付前并选中（后端给出的顺序不影响）。 */
const expectAlipayFirstAndSelected = () => {
  const radios = screen.getAllByRole("radio").filter((r) => (r as HTMLInputElement).name === "pay-with") as HTMLInputElement[];
  expect(radios.map((r) => [r.value, r.checked])).toEqual([["ALIPAY", true], ["WECHAT_PAY", false]]);
};
const GO = { type: "REDIRECT_URL", value: "https://openapi.alipay.com/gateway.do?method=alipay.trade.page.pay&sign=abc" };
let go: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  calls.length = 0;
  go = vi.spyOn(browser, "go").mockImplementation(() => undefined);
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
  go.mockRestore();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.useRealTimers();
});

describe("支付宝工具", () => {
  it("选项、提交体与跳转地址（只认 http / https）", () => {
    expect(alipayOffered(CN_OPTIONS)).toBe(true);
    expect(alipayOffered([{ method: "ALIPAY", provider: "other" }])).toBe(false);
    expect(alipayOffered(null)).toBe(false);
    expect(alipayMethodBody()).toEqual({ methodType: "ALIPAY" });
    expect(redirectOf({ paymentStatus: "REQUIRES_ACTION", nextAction: GO })).toBe(GO.value);
    expect(redirectOf({ paymentStatus: "REQUIRES_ACTION", nextAction: { type: "REDIRECT_URL", value: "javascript:alert(1)" } })).toBeNull();
    expect(redirectOf({ paymentStatus: "REQUIRES_ACTION", nextAction: { type: "QR_CODE", value: "weixin://x" } })).toBeNull();
    expect(redirectOf({ paymentStatus: "SUCCEEDED", nextAction: GO })).toBeNull();
  });
});

describe("结算页支付宝", () => {
  it("支付宝排第一且缺省选中（cn-#132）→ 提交 → 整页跳到支付宝收银台", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: CN_OPTIONS },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P8", paymentStatus: "REQUIRES_ACTION", nextAction: GO } },
    );
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByTestId("alipay-note")).toBeTruthy();
    expectAlipayFirstAndSelected();
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| )/ }));
    await waitFor(() => expect(go).toHaveBeenCalledWith(GO.value));
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body?.paymentMethod).toEqual({ methodType: "ALIPAY" });
    expect(router.push).not.toHaveBeenCalled();
  });
});

describe("只有一种支付方式", () => {
  it("结算页与重新支付页都显示这一项并选中（cn-#89）", async () => {
    const only = CN_OPTIONS.slice(1);
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: only },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { path: "/api/buyer/v1/orders/parents/P5/payment-result", body: { status: "FAILED", parentOrderNo: "P5", payAmount: { amount: "88.00", currency: "CNY" }, orders: [] } },
    );
    const checkout = render(<CheckoutView sid="sid-1" />);
    expect(((await screen.findByRole("radio", { name: "Alipay" })) as HTMLInputElement).checked).toBe(true);
    expect(screen.queryByRole("radio", { name: "WeChat Pay" })).toBeNull();
    checkout.unmount();
    render(<RepayView parent="P5" />);
    expect(((await screen.findByRole("radio", { name: "Alipay" })) as HTMLInputElement).checked).toBe(true);
  });
});

describe("重新支付页支付宝", () => {
  it("支付宝排第一且缺省选中（cn-#132）→ 提交 → 跳转", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: CN_OPTIONS },
      { path: "/api/buyer/v1/orders/parents/P5/payment-result", body: { status: "FAILED", parentOrderNo: "P5", payAmount: { amount: "88.00", currency: "CNY" }, orders: [] } },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P5/pay", body: { parentOrderNo: "P5", paymentStatus: "REQUIRES_ACTION", nextAction: GO } },
    );
    render(<RepayView parent="P5" />);
    expect(await screen.findByTestId("alipay-note")).toBeTruthy();
    expectAlipayFirstAndSelected();
    fireEvent.click(await screen.findByRole("button", { name: /^Pay(?:$| )/ }));
    await waitFor(() => expect(go).toHaveBeenCalledWith(GO.value));
    expect(calls.find((c) => c.path.endsWith("/pay"))?.body?.paymentMethod).toEqual({ methodType: "ALIPAY" });
  });
});
