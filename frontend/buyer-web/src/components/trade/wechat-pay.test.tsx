import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PaymentOption } from "@/lib/paypal";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { checkoutPage } from "@/lib/trade.fixture";
import { CheckoutView } from "./checkout-view";
import { RepayView } from "./orders-view";
import { browser } from "./alipay";
import {
  cardOffered,
  jsapiParamsOf,
  qrCodeOf,
  wechatBridge,
  wechatMethodBody,
  wechatOffered,
  wechatPayerAuthUrl,
} from "./wechat-pay";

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

/** 中国站收银台选项：只有微信支付（与支付宝），没有卡。 */
const CN_OPTIONS: PaymentOption[] = [
  { method: "WECHAT_PAY", provider: "wechatpay", clientConfig: {} },
  { method: "ALIPAY", provider: "alipay", clientConfig: {} },
];
const QR = { type: "QR_CODE", value: "weixin://wxpay/bizpayurl?pr=TXN1" };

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

describe("微信支付工具", () => {
  it("选项、提交体与扫码链接", () => {
    expect(wechatOffered(CN_OPTIONS)).toBe(true);
    expect(wechatOffered([{ method: "WECHAT_PAY", provider: "other" }])).toBe(false);
    expect(wechatOffered(null)).toBe(false);
    expect(cardOffered(CN_OPTIONS)).toBe(false);
    expect(cardOffered(null)).toBe(true);
    expect(cardOffered([{ method: "CARD" }])).toBe(true);
    expect(wechatMethodBody()).toEqual({ methodType: "WECHAT_PAY" });
    expect(qrCodeOf({ paymentStatus: "REQUIRES_ACTION", nextAction: QR })).toBe(QR.value);
    expect(qrCodeOf({ paymentStatus: "REQUIRES_ACTION", nextAction: { type: "CLIENT_SECRET", value: "pi_s" } })).toBeNull();
    expect(qrCodeOf({ paymentStatus: "SUCCEEDED", nextAction: QR })).toBeNull();
  });
});

describe("结算页微信支付", () => {
  it("中国站：收银台选项没到之前显示加载中，不闪银行卡表单（cn-#76）", async () => {
    let release: (() => void) | undefined;
    const gate = new Promise<void>((r) => (release = r));
    serve({ path: "/api/buyer/v1/checkout/sessions/", body: checkoutPage() });
    const base = globalThis.fetch;
    vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
      if (!String(url).includes("/payment-methods/options")) return base(url, init);
      await gate;
      return new Response(JSON.stringify(CN_OPTIONS), { status: 200, headers: { "content-type": "application/json" } });
    });
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY", taxInclusive: true }}>
        <CheckoutView sid="s1" />
      </SiteParamsProvider>,
    );
    expect(await screen.findByText("Loading payment options…")).toBeTruthy();
    expect(screen.queryByTestId("payment-element")).toBeNull();
    release?.();
    await waitFor(() => expect(screen.queryByText("Loading payment options…")).toBeNull());
    expect(screen.queryByTestId("payment-element")).toBeNull();
  });

  const checkoutRoutes = (...extra: Route[]): Route[] => [
    { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
    { path: "/api/buyer/v1/addresses", body: [] },
    { path: "/api/buyer/v1/payment-methods", body: [] },
    { path: "/api/buyer/v1/payment-methods/options", body: CN_OPTIONS },
    { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
    ...extra,
  ];

  it("没有卡时缺省微信支付 → 提交 → 二维码 → 轮询带 sync → 付款成功跳结果页", async () => {
    serve(
      ...checkoutRoutes(
        { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P8", paymentStatus: "REQUIRES_ACTION", nextAction: QR } },
        { path: "/api/buyer/v1/orders/parents/P8/payment-result", body: { status: "SUCCEEDED", parentOrderNo: "P8", orders: [] } },
      ),
    );
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByTestId("wechat-pay-note")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    expect(await screen.findByTestId("wechat-qr")).toBeTruthy();
    const submit = calls.find((c) => c.path.endsWith("/submit"));
    expect(submit?.body?.paymentMethod).toEqual({ methodType: "WECHAT_PAY" });
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P8"), { timeout: 4000 });
    expect(calls.some((c) => c.path === "/api/buyer/v1/orders/parents/P8/payment-result?sync=true")).toBe(true);
  });

  it("“已完成付款”直接去结果页；没有二维码时也去结果页", async () => {
    serve(
      ...checkoutRoutes(
        { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P9", paymentStatus: "REQUIRES_ACTION", nextAction: QR } },
        { path: "/api/buyer/v1/orders/parents/P9/payment-result", body: { status: "PROCESSING", parentOrderNo: "P9", orders: [] } },
      ),
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByTestId("wechat-pay-note");
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    fireEvent.click(await screen.findByRole("button", { name: "I’ve paid" }));
    expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P9");
  });
});

describe("重新支付页微信支付", () => {
  it("提交 → 二维码 → 已完成付款去结果页", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/payment-methods/options", body: CN_OPTIONS },
      { path: "/api/buyer/v1/orders/parents/P5/payment-result", body: { status: "FAILED", parentOrderNo: "P5", payAmount: { amount: "88.00", currency: "CNY" }, orders: [] } },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P5/pay", body: { parentOrderNo: "P5", paymentStatus: "REQUIRES_ACTION", nextAction: QR } },
    );
    render(<RepayView parent="P5" />);
    await screen.findByTestId("wechat-pay-note");
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    expect(await screen.findByTestId("wechat-qr")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/pay"))?.body?.paymentMethod).toEqual({ methodType: "WECHAT_PAY" });
    fireEvent.click(screen.getByRole("button", { name: "I’ve paid" }));
    expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P5");
  });
});

/** 手机微信内置浏览器（公众号 JSAPI，cn-#68）。 */
describe("微信内置浏览器公众号支付", () => {
  const JSAPI_PARAMS = { appId: "wx-oa", timeStamp: "1", nonceStr: "n", package: "prepay_id=wx1", signType: "RSA", paySign: "s" };
  const JSAPI = { type: "WECHAT_JSAPI", value: JSON.stringify(JSAPI_PARAMS) };
  const AUTH_OPTIONS: PaymentOption[] = [
    { method: "WECHAT_PAY", provider: "wechatpay", clientConfig: { payerAuthUrl: "/api/buyer/v1/auth/wechat/payer" } },
  ];
  const repayRoutes = (options: PaymentOption[], ...extra: Route[]): Route[] => [
    { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
    { path: "/api/buyer/v1/payment-methods", body: [] },
    { path: "/api/buyer/v1/payment-methods/options", body: options },
    { path: "/api/buyer/v1/orders/parents/P5/payment-result", body: { status: "FAILED", parentOrderNo: "P5", payAmount: { amount: "88.00", currency: "CNY" }, orders: [] } },
    ...extra,
  ];

  it("授权地址与调起参数包只认合法的", () => {
    expect(wechatPayerAuthUrl(AUTH_OPTIONS)).toBe("/api/buyer/v1/auth/wechat/payer");
    expect(wechatPayerAuthUrl(CN_OPTIONS)).toBeNull();
    expect(wechatPayerAuthUrl([{ method: "WECHAT_PAY", clientConfig: { payerAuthUrl: "//evil.test/x" } }])).toBeNull();
    expect(jsapiParamsOf({ paymentStatus: "REQUIRES_ACTION", nextAction: JSAPI })).toEqual(JSAPI_PARAMS);
    expect(jsapiParamsOf({ paymentStatus: "REQUIRES_ACTION", nextAction: { type: "WECHAT_JSAPI", value: "not json" } })).toBeNull();
    expect(jsapiParamsOf({ paymentStatus: "REQUIRES_ACTION", nextAction: QR })).toBeNull();
  });

  it("还没有公众号 openid：点付款先跳去静默授权（带回当前页），不提交", async () => {
    const go = vi.spyOn(browser, "go").mockImplementation(() => undefined);
    serve(...repayRoutes(AUTH_OPTIONS));
    render(<RepayView parent="P5" />);
    await screen.findByTestId("wechat-pay-note");
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    expect(go).toHaveBeenCalledWith(`/api/buyer/v1/auth/wechat/payer?next=${encodeURIComponent(window.location.pathname + window.location.search)}`);
    expect(calls.some((c) => c.path.endsWith("/pay"))).toBe(false);
    go.mockRestore();
  });

  it("有 openid：提交 → WeixinJSBridge 调起 → 去结果页", async () => {
    const invoke = vi.fn((_api: string, _p: Record<string, string>, cb: (r: { err_msg?: string }) => void) =>
      cb({ err_msg: "get_brand_wcpay_request:ok" }),
    );
    const ready = vi.spyOn(wechatBridge, "ready").mockResolvedValue({ invoke });
    serve(
      ...repayRoutes(CN_OPTIONS, {
        method: "POST",
        path: "/api/buyer/v1/orders/parents/P5/pay",
        body: { parentOrderNo: "P5", paymentStatus: "REQUIRES_ACTION", nextAction: JSAPI },
      }),
    );
    render(<RepayView parent="P5" />);
    await screen.findByTestId("wechat-pay-note");
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P5"));
    expect(invoke).toHaveBeenCalledWith("getBrandWCPayRequest", JSAPI_PARAMS, expect.any(Function));
    expect(screen.queryByTestId("wechat-qr")).toBeNull();
    ready.mockRestore();
  });
});
