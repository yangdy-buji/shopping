import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { cardLabel } from "@/lib/payment-methods";
import { approveInPopup, paypalConfig, paypalMethodBody, sdkUrl, type PaymentOption } from "@/lib/paypal";
import { checkoutPage } from "@/lib/trade.fixture";
import { buildPaymentCsp, paypalCspSources } from "@/proxy";
import { CheckoutView } from "./checkout-view";
import { RepayView } from "./orders-view";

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

const MOCK_ORIGIN = "http://localhost:12113";
const PAYPAL_OPTIONS: PaymentOption[] = [
  { method: "CARD", provider: "stripe", clientConfig: {} },
  { method: "PAYPAL", provider: "paypal", clientConfig: { clientId: "mock_paypal_client_dev", environment: "mock" } },
];

/** 假弹窗：记录批准页地址；closed 可控。 */
function fakePopup() {
  const popup = { closed: false, close: vi.fn(() => (popup.closed = true)), location: { href: "" } };
  return popup;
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
  vi.useRealTimers();
});

describe("PayPal 工具", () => {
  it("收银台选项、提交体、SDK 地址、卡面文案", () => {
    expect(paypalConfig(PAYPAL_OPTIONS)).toEqual({ clientId: "mock_paypal_client_dev", environment: "mock" });
    expect(paypalConfig([{ method: "PAYPAL", provider: "paypal", clientConfig: { clientId: "A", environment: "sandbox" } }])).toEqual({
      clientId: "A",
      environment: "sandbox",
    });
    expect(paypalConfig([{ method: "CARD", provider: "stripe" }])).toBeNull();
    expect(paypalConfig(null)).toBeNull();
    expect(paypalMethodBody("5O190127TN364715T")).toEqual({ methodType: "PAYPAL", confirmationRef: "5O190127TN364715T" });
    expect(sdkUrl("cid")).toBe("https://www.paypal.com/sdk/js?client-id=cid&currency=USD&intent=capture&components=buttons");
    expect(cardLabel({ brand: "paypal", last4: undefined, method: "CARD" }, testT("lib.paymentMethods"))).toBe("PayPal");
  });

  it("批准消息：只接受批准页同源、订单号一致的消息；关闭弹窗视为取消", async () => {
    const popup = fakePopup();
    const p = approveInPopup(popup as unknown as Window, `${MOCK_ORIGIN}/checkoutnow?token=ORDER1`, "ORDER1");
    expect(popup.location.href).toBe(`${MOCK_ORIGIN}/checkoutnow?token=ORDER1`);
    // 伪造来源与别的订单号被忽略
    window.dispatchEvent(new MessageEvent("message", { origin: "https://evil.example", data: { source: "paypal-mock", status: "approved", orderID: "ORDER1" } }));
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "approved", orderID: "OTHER" } }));
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "approved", orderID: "ORDER1" } }));
    await expect(p).resolves.toBe("ORDER1");

    vi.useFakeTimers();
    const popup2 = fakePopup();
    const p2 = approveInPopup(popup2 as unknown as Window, `${MOCK_ORIGIN}/checkoutnow?token=ORDER2`, "ORDER2");
    popup2.closed = true;
    vi.advanceTimersByTime(600);
    await expect(p2).rejects.toThrow("canceled");
  });

  it("CSP：live / sandbox 才放行 PayPal 来源，mock 不放行", () => {
    expect(paypalCspSources("mock")).toEqual({ frame: [], img: [] });
    expect(paypalCspSources(undefined)).toEqual({ frame: [], img: [] });
    const live = buildPaymentCsp("n", [], paypalCspSources("live"));
    expect(live).toContain("frame-src https://js.stripe.com https://hooks.stripe.com https://challenges.cloudflare.com https://www.paypal.com;");
    expect(live).toContain("connect-src 'self' https://api.stripe.com https://www.paypal.com;");
    expect(live).toContain("img-src 'self' data: https://*.stripe.com https://www.paypalobjects.com;");
    expect(live).not.toContain("sandbox");
    expect(buildPaymentCsp("n", [], paypalCspSources("sandbox"))).toContain("https://www.sandbox.paypal.com");
    expect(buildPaymentCsp("n", [], paypalCspSources("mock"))).not.toContain("paypal");
  });
});

describe("结算页 PayPal（模拟环境）", () => {
  const checkoutRoutes = (submit: Route): Route[] => [
    { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
    { path: "/api/buyer/v1/addresses", body: [] },
    { path: "/api/buyer/v1/payment-methods", body: [] },
    { path: "/api/buyer/v1/payment-methods/options", body: PAYPAL_OPTIONS },
    { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
    {
      method: "POST",
      path: "/api/buyer/v1/checkout/sessions/sid-1/paypal-order",
      body: { provider: "paypal", orderId: "ORDER9", approveUrl: `${MOCK_ORIGIN}/checkoutnow?token=ORDER9`, amount: { amount: "10.00", currency: "USD" } },
    },
    submit,
  ];

  it("选 PayPal → 建单 → 弹窗批准 → 带订单号提交 → 结果页", async () => {
    serve(...checkoutRoutes({ method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P7", paymentStatus: "SUCCEEDED" } }));
    const popup = fakePopup();
    vi.stubGlobal("open", vi.fn(() => popup));
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    expect(screen.getByTestId("paypal-mock-note")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^Pay(?:$| \$)/ })).toBeNull();
    fireEvent.click(screen.getByTestId("paypal-button"));
    await waitFor(() => expect(popup.location.href).toBe(`${MOCK_ORIGIN}/checkoutnow?token=ORDER9`));
    const order = calls.find((c) => c.path.endsWith("/paypal-order"));
    expect(order?.body).toEqual({ submitToken: expect.any(String) });
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "approved", orderID: "ORDER9" } }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P7"));
    const submit = calls.find((c) => c.path.endsWith("/submit"));
    expect(submit?.body?.paymentMethod).toEqual({ methodType: "PAYPAL", confirmationRef: "ORDER9" });
    expect(submit?.body?.submitToken).toBe(order?.body?.submitToken);
  });

  it("买家在 PayPal 取消：不提交、不报错", async () => {
    serve(...checkoutRoutes({ method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: {} }));
    const popup = fakePopup();
    vi.stubGlobal("open", vi.fn(() => popup));
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    fireEvent.click(screen.getByTestId("paypal-button"));
    await waitFor(() => expect(popup.location.href).toContain("ORDER9"));
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "canceled", orderID: "ORDER9" } }));
    await waitFor(() => expect(screen.getByTestId("paypal-button").hasAttribute("disabled")).toBe(false));
    expect(calls.find((c) => c.path.endsWith("/submit"))).toBeUndefined();
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("弹窗被拦截：提示允许弹窗", async () => {
    serve(...checkoutRoutes({ method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: {} }));
    vi.stubGlobal("open", vi.fn(() => null));
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    fireEvent.click(screen.getByTestId("paypal-button"));
    expect(await screen.findByRole("alert")).toHaveProperty("textContent", "Please allow pop-ups for this site to pay with PayPal.");
  });

  it("没有 PayPal 选项（未配置凭证）时不显示切换", async () => {
    serve(...checkoutRoutes({ method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: {} }).map((r) =>
      r.path.endsWith("/options") ? { ...r, body: [PAYPAL_OPTIONS[0]] } : r,
    ));
    render(<CheckoutView sid="sid-1" />);
    await screen.findByRole("button", { name: /^Pay(?:$| \$)/ });
    await waitFor(() => expect(calls.some((c) => c.path.includes("/payment-methods/options"))).toBe(true));
    expect(screen.queryByTestId("pay-with")).toBeNull();
  });
});

describe("重新支付 PayPal", () => {
  it("按父单建单 → 批准 → 调 /pay（PAYPAL）", async () => {
    serve(
      { path: "/api/buyer/v1/orders/parents/P5/payment-result", body: { status: "FAILED", payAmount: { amount: "25.00", currency: "USD" } } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: PAYPAL_OPTIONS },
      // /pay 是 /paypal-order 的前缀：桩按“后登记优先”匹配，建单路由放在后面
      { method: "POST", path: "/api/buyer/v1/orders/parents/P5/pay", body: { parentOrderNo: "P5", paymentStatus: "SUCCEEDED" } },
      {
        method: "POST",
        path: "/api/buyer/v1/orders/parents/P5/paypal-order",
        body: { provider: "paypal", orderId: "ORDER5", approveUrl: `${MOCK_ORIGIN}/checkoutnow?token=ORDER5` },
      },
    );
    const popup = fakePopup();
    vi.stubGlobal("open", vi.fn(() => popup));
    render(<RepayView parent="P5" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    fireEvent.click(screen.getByTestId("paypal-button"));
    await waitFor(() => expect(popup.location.href).toContain("ORDER5"));
    window.dispatchEvent(new MessageEvent("message", { origin: MOCK_ORIGIN, data: { source: "paypal-mock", status: "approved", orderID: "ORDER5" } }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P5"));
    expect(calls.find((c) => c.path.endsWith("/P5/pay"))?.body).toMatchObject({ paymentMethod: { methodType: "PAYPAL", confirmationRef: "ORDER5" } });
    expect(calls.find((c) => c.path.includes("/payment-methods/options"))?.path).toContain("amount=25.00");
  });
});

describe("结算页 PayPal（沙箱 / 生产：JS SDK）", () => {
  const SANDBOX = [{ method: "PAYPAL", provider: "paypal", clientConfig: { clientId: "sb-client", environment: "sandbox" } }];
  const routesFor = (): Route[] => [
    { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
    { path: "/api/buyer/v1/addresses", body: [] },
    { path: "/api/buyer/v1/payment-methods", body: [] },
    { path: "/api/buyer/v1/payment-methods/options", body: SANDBOX },
    { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
    { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P6", paymentStatus: "SUCCEEDED" } },
    { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/paypal-order", body: { provider: "paypal", orderId: "SDKORDER" } },
  ];

  /** 拦截 SDK 脚本插入：onload / onerror 由用例决定，记录脚本地址与 nonce 属性。 */
  function interceptScript(outcome: "load" | "error") {
    const appended: HTMLScriptElement[] = [];
    const original = document.head.appendChild.bind(document.head);
    vi.spyOn(document.head, "appendChild").mockImplementation(<T extends Node>(node: T): T => {
      if (node instanceof HTMLScriptElement && node.src.includes("paypal.com/sdk/js")) {
        appended.push(node);
        setTimeout(() => (outcome === "load" ? node.onload?.(new Event("load")) : node.onerror?.(new Event("error"))), 0);
        return node;
      }
      return original(node);
    });
    return appended;
  }

  it("SDK 加载失败：提示暂不可用（不影响卡支付）", async () => {
    serve(...routesFor());
    const scripts = interceptScript("error");
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    expect(await screen.findByText(/PayPal is temporarily unavailable/)).toBeTruthy();
    expect(scripts[0]?.src).toBe(sdkUrl("sb-client"));
    vi.restoreAllMocks();
  });

  it("SDK 按钮：createOrder 调后端建单、onApprove 带订单号提交", async () => {
    serve(...routesFor());
    let opts: { createOrder: () => Promise<string>; onApprove: (d: { orderID: string }) => Promise<void> } | undefined;
    const render$ = vi.fn(async () => {});
    vi.stubGlobal("paypal", {
      Buttons: (o: typeof opts) => {
        opts = o;
        return { render: render$, close: vi.fn() };
      },
    });
    interceptScript("load");
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("PayPal"));
    await waitFor(() => expect(render$).toHaveBeenCalled());
    expect(screen.getByTestId("paypal-sdk-buttons")).toBeTruthy();
    await expect(opts!.createOrder()).resolves.toBe("SDKORDER");
    await opts!.onApprove({ orderID: "SDKORDER" });
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P6"));
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body?.paymentMethod).toEqual({ methodType: "PAYPAL", confirmationRef: "SDKORDER" });
    vi.restoreAllMocks();
  });
});
