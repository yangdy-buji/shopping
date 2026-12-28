import { act, cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { orderDetail } from "@/lib/trade.fixture";
import { CheckoutView } from "./checkout-view";
import { OrderDetailView } from "./order-detail-view";
import { PaymentResultView } from "./payment-result-view";

/** 付款后回到网站（cn-#140）：直接看到订单详情；结算页被重新加载时不再回首页。 */
const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  PaymentElement: () => <div />,
  useStripe: () => ({}),
  useElements: () => ({}),
}));

let reply: (path: string) => { status?: number; body: unknown } | undefined = () => undefined;
const paths: string[] = [];
const cn = (ui: React.ReactNode) => (
  <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY", taxInclusive: true }}>{ui}</SiteParamsProvider>
);
const result = (status: string, orderNos: string[]) => ({
  status,
  parentOrderNo: "P1",
  payAmount: { amount: "0.10", currency: "CNY" },
  orders: orderNos.map((orderNo) => orderDetail({ orderNo })),
});
const resultCalls = () => paths.filter((p) => p.includes("/payment-result")).length;

beforeEach(() => {
  paths.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => {
      paths.push(String(url));
      const hit = reply(String(url));
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit ? (hit.status ?? 200) : 404,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("支付结果页", () => {
  it("中国站付款成功且只有一单：换到订单详情", async () => {
    reply = (p) => (p.includes("/payment-result") ? { body: result("SUCCEEDED", ["S1"]) } : undefined);
    render(cn(<PaymentResultView parent="P1" />));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders/S1?paid=1"));
  });

  it("拆成多单或美国站：留在结果页", async () => {
    reply = (p) => (p.includes("/payment-result") ? { body: result("SUCCEEDED", ["S1", "S2"]) } : undefined);
    render(cn(<PaymentResultView parent="P1" />));
    await screen.findByText(/Shipment 2 of 2/);
    cleanup();
    reply = (p) => (p.includes("/payment-result") ? { body: result("SUCCEEDED", ["S1"]) } : undefined);
    render(<PaymentResultView parent="P1" />);
    await screen.findByText("Thank you, your order is placed");
    expect(router.replace).not.toHaveBeenCalled();
  });

  it("处理中先不给去付款入口，查满一轮才给；切回浏览器时重新查", async () => {
    vi.useFakeTimers();
    reply = (p) => (p.includes("/payment-result") ? { body: result("PROCESSING", ["S1"]) } : undefined);
    render(cn(<PaymentResultView parent="P1" />));
    await act(async () => void (await vi.advanceTimersByTimeAsync(2000)));
    expect(screen.getByText("We're confirming your payment")).toBeTruthy();
    expect(screen.queryByTestId("not-paid-yet")).toBeNull();
    for (let i = 0; i < 16; i++) await act(async () => void (await vi.advanceTimersByTimeAsync(2000)));
    expect(screen.getByTestId("not-paid-yet").getAttribute("href")).toBe("/pay?parent=P1");
    const before = resultCalls();
    reply = (p) => (p.includes("/payment-result") ? { body: result("SUCCEEDED", ["S1"]) } : undefined);
    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(resultCalls()).toBe(before + 1);
    expect(router.replace).toHaveBeenCalledWith("/orders/S1?paid=1");
  });
});

describe("结算页被重新加载", () => {
  const expired = (details: Record<string, string>) => {
    reply = (p) =>
      p.includes("/checkout/sessions/") ? { status: 410, body: { code: "CHECKOUT_SESSION_EXPIRED", message: "expired", details } } : undefined;
  };

  it("已经下单：去支付结果页；没下单照旧按来源返回", async () => {
    expired({ source: "BUY_NOW", parentOrderNo: "P1" });
    render(cn(<CheckoutView sid="sid-1" />));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/checkout/result?parent=P1"));
    cleanup();
    router.replace.mockReset();
    expired({ source: "BUY_NOW" });
    render(cn(<CheckoutView sid="sid-1" />));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/"));
  });
});

describe("订单详情", () => {
  it("刚付完款显示“付款成功”；待付款、已取消不显示", async () => {
    for (const [status, shown] of [["WAIT_SHIP", true], ["WAIT_PAY", false], ["CLOSED", false]] as const) {
      reply = (p) => (/\/orders\/S1$/.test(p) ? { body: orderDetail({ orderNo: "S1", status, progress: undefined }) } : undefined);
      render(<OrderDetailView orderNo="S1" justPaid />);
      await screen.findByRole("link", { name: "Contact customer service" });
      expect(!!screen.queryByTestId("just-paid")).toBe(shown);
      cleanup();
    }
  });
});
