import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { checkoutPage, orderDetail } from "@/lib/trade.fixture";
import { CheckoutView } from "./checkout-view";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { OrderDetailView } from "./orders-view";
import { ReceiptView } from "./receipt-view";

/** 中国站买家页（C4-2c，cn-#45）：结算页“不支持无理由退货”、确认收货先问一次并提示自动确认时间。 */
const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({
  useRouter: () => router,
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  PaymentElement: () => <div />,
  useStripe: () => ({}),
  useElements: () => ({}),
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string }[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};

beforeEach(() => {
  calls.length = 0;
  vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_123");
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path });
      const hit = [...routes]
        .reverse()
        .find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(
        JSON.stringify(
          hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" },
        ),
        {
          status,
          headers: { "content-type": "application/json" },
        },
      );
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

const base = [
  {
    path: "/api/buyer/v1/auth/session",
    body: { userId: "1", displayName: "ann" },
  },
  { path: "/api/buyer/v1/addresses", body: [] },
  { path: "/api/buyer/v1/payment-methods", body: [] },
];

describe("结算页退货政策", () => {
  it("生鲜写明质量问题的申请时限（cn-#145）", async () => {
    const page = checkoutPage();
    const line = page.components!["line:L1"]!;
    page.components!["line:L1"] = { ...line, data: { ...line.data, returnable: false, qualityHours: 48 } };
    serve(...base, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    render(<CheckoutView sid="sid-1" />);
    expect((await screen.findByTestId("line-not-returnable")).textContent).toContain("within 48 hours of delivery or pickup");
  });

  it("商品不支持无理由退货时行上明示，支持的不显示", async () => {
    const page = checkoutPage();
    const line = page.components!["line:L1"]!;
    page.components!["line:L1"] = {
      ...line,
      data: { ...line.data, returnable: false },
    };
    page.components!["line:L2"] = {
      ...line,
      id: "line:L2",
      data: { ...line.data, lineKey: "L2", title: "Mug", returnable: true },
    };
    page.hierarchy!.children!["group:G1"] = [
      ...(page.hierarchy!.children!["group:G1"] ?? []),
      "line:L2",
    ];
    serve(...base, {
      path: "/api/buyer/v1/checkout/sessions/sid-1",
      body: page,
    });
    render(<CheckoutView sid="sid-1" />);
    await screen.findByTestId("line-not-returnable");
    expect(screen.getAllByText("Mug").length).toBeGreaterThan(0);
    expect(screen.getAllByTestId("line-not-returnable")).toHaveLength(1);
    expect(screen.getByTestId("line-not-returnable").textContent).toBe(
      "Not returnable",
    );
  });
});

describe("价内含税站点的结算摘要（cn-#55）", () => {
  const zeroTax = () => {
    const page = checkoutPage();
    const summary = page.components!["summary"]!;
    page.components!["summary"] = { ...summary, data: { ...summary.data, tax: { amount: "0.00", currency: "CNY" }, regulatoryFee: undefined } };
    return page;
  };

  it("价内含税且税额为 0 时不显示销售税行", async () => {
    serve(...base, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: zeroTax() });
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY", taxInclusive: true }}>
        <CheckoutView sid="sid-1" />
      </SiteParamsProvider>,
    );
    await screen.findByText("Order total");
    expect(screen.queryByText("Sales tax")).toBeNull();
  });

  it("价外税站点照常显示销售税行（税额为 0 也显示）", async () => {
    serve(...base, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: zeroTax() });
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText("Order total");
    expect(screen.getByText("Sales tax")).toBeTruthy();
  });

  const cny = (amount: string) => ({ amount, currency: "CNY" });
  const CN_TAX_INCLUSIVE = { ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY", taxInclusive: true };
  const zeroTaxOrder = () =>
    orderDetail({ price: { itemAmount: cny("59.00"), freight: cny("5.95"), tax: cny("0.00"), payAmount: cny("64.95") } });
  const receipt = {
    receiptNo: "RP1",
    revision: 1,
    parentOrderNo: "P1",
    orderedAt: "2026-12-01T10:00:00Z",
    paidAt: "2026-12-01T10:01:00Z",
    orders: [{ orderNo: "S1", lines: [{ itemId: "9", itemType: "GOODS", title: "电水壶", quantity: "1", unitPrice: cny("59.00"), payAmount: cny("59.00") }] }],
    totals: { itemAmount: cny("59.00"), orderPromo: cny("0.00"), coupon: cny("0.00"), shippingDiscount: cny("0.00"), freight: cny("5.95"), tax: cny("0.00"), regulatoryFee: cny("0.00"), payAmount: cny("64.95") },
  };

  it("订单详情：价内含税且税额为 0 时不显示销售税行，价外税站点照常显示", async () => {
    serve(...base, { path: "/api/buyer/v1/orders/S1", body: zeroTaxOrder() });
    const { unmount } = render(
      <SiteParamsProvider value={CN_TAX_INCLUSIVE}>
        <OrderDetailView orderNo="S1" />
      </SiteParamsProvider>,
    );
    await screen.findAllByText("Items");
    expect(screen.queryByText("Sales tax")).toBeNull();
    unmount();
    render(<OrderDetailView orderNo="S1" />);
    await screen.findAllByText("Items");
    expect(screen.getByText("Sales tax")).toBeTruthy();
  });

  it("收据：价内含税且税额为 0 时不显示销售税行，价外税站点照常显示", async () => {
    serve(...base, { path: "/api/buyer/v1/orders/parents/P1/receipt", body: receipt });
    const { unmount } = render(
      <SiteParamsProvider value={CN_TAX_INCLUSIVE}>
        <ReceiptView parentOrderNo="P1" />
      </SiteParamsProvider>,
    );
    await screen.findByText("Total paid");
    expect(screen.queryByText("Sales tax")).toBeNull();
    unmount();
    render(<ReceiptView parentOrderNo="P1" />);
    await screen.findByText("Total paid");
    expect(screen.getByText("Sales tax")).toBeTruthy();
  });
});

describe("确认收货", () => {
  const shipped = (deadline?: string) =>
    orderDetail({
      status: "SHIPPED",
      statusText: "Shipped",
      actions: [{ code: "CONFIRM_RECEIPT", enabled: true, deadline }],
    });

  it("先问一次；“还没收到”不提交，确认后提交并刷新", async () => {
    serve(
      ...base,
      {
        path: "/api/buyer/v1/orders/S1",
        body: shipped("2026-12-20T02:00:00Z"),
      },
      {
        method: "POST",
        path: "/api/buyer/v1/orders/S1/confirm-receipt",
        body: orderDetail({
          status: "COMPLETED",
          statusText: "Completed",
          actions: [],
        }),
      },
    );
    render(<OrderDetailView orderNo="S1" />);
    await screen.findByRole("button", { name: "Confirm receipt" });
    expect(screen.getByTestId("auto-confirm").textContent).toContain(
      "confirmed automatically",
    );
    fireEvent.click(screen.getByRole("button", { name: "Confirm receipt" }));
    expect(screen.getByTestId("confirm-receipt-ask").textContent).toContain(
      "Did you receive everything",
    );
    fireEvent.click(screen.getByRole("button", { name: "Not yet" }));
    expect(calls.some((c) => c.path.endsWith("/confirm-receipt"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "Confirm receipt" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, I received it" }));
    expect(
      await screen.findByText("Thanks! This order is marked as received."),
    ).toBeTruthy();
    await waitFor(() =>
      expect(
        screen.queryByRole("button", { name: "Confirm receipt" }),
      ).toBeNull(),
    );
    expect(
      calls.filter(
        (c) => c.method === "POST" && c.path.endsWith("/confirm-receipt"),
      ),
    ).toHaveLength(1);
  });

  it("没有自动确认时间时不显示提示；失败给出提示", async () => {
    serve(
      ...base,
      { path: "/api/buyer/v1/orders/S1", body: shipped() },
      {
        method: "POST",
        path: "/api/buyer/v1/orders/S1/confirm-receipt",
        status: 409,
        body: {
          code: "TRADE_ACTION_NOT_ALLOWED",
          message: "This order can't be confirmed right now.",
        },
      },
    );
    render(<OrderDetailView orderNo="S1" />);
    await screen.findByRole("button", { name: "Confirm receipt" });
    expect(screen.queryByTestId("auto-confirm")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Confirm receipt" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, I received it" }));
    expect((await screen.findByRole("status")).textContent).toBe(
      "This order can't be confirmed right now.",
    );
  });
});
