import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { BuyBox } from "@/components/product/buy-box";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS, type StoreFreeShipping } from "@/lib/site";
import { readShipRegion, rememberShipRegion } from "@/lib/ship-region";
import type { ProductPage } from "@/lib/product";
import { cartPage } from "@/lib/trade.fixture";
import { CartView } from "./cart-view";
import { AcceptedPayments, reachesFreeShipping, ShippingEstimateBox } from "./shipping-estimate";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
  usePathname: () => "/",
}));

type Route = { path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { path: string; clientType: string | null }[] = [];
const ESTIMATE = "/api/buyer/v1/offers/shipping-estimate";
const cny = (amount: string) => ({ amount, currency: "CNY" });
const PROVINCES = {
  path: "/api/buyer/v1/geo/regions",
  body: [
    { code: "330000", name: "浙江省", level: 1 },
    { code: "440000", name: "广东省", level: 1 },
  ],
};
const DELIVERABLE = { shippable: true, deliverable: true, freight: cny("8.00"), earliest: "2026-12-25", latest: "2026-12-26" };
const ITEMS = [
  { offerId: "7001", quantity: "2" },
  { offerId: "7002", quantity: "1" },
];
const CN = { ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY" };
const FREE_OVER_99: StoreFreeShipping = { threshold: cny("99.00"), standardOnly: false };

beforeEach(() => {
  calls.length = 0;
  routes = [PROVINCES, { path: ESTIMATE, body: DELIVERABLE }];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const path = String(url);
      calls.push({ path, clientType: new Headers(init?.headers).get("X-Client-Type") });
      const hit = [...routes].reverse().find((r) => path.startsWith(r.path));
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit?.status ?? (hit ? 200 : 404),
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.localStorage.clear();
});

const pick = async (code: string) => {
  await screen.findByRole("option", { name: "浙江省" });
  fireEvent.change(screen.getByLabelText("Deliver to"), { target: { value: code } });
};

describe("中国站运费与预计送达（cn-#99）", () => {
  it("先选省份再查询；多件一起试算，换省份重新查，省份记在本浏览器", async () => {
    render(<ShippingEstimateBox items={ITEMS} subtotal={cny("50.00")} freeShipping={FREE_OVER_99} />);
    expect(screen.getByText(/Choose a province to see/)).toBeTruthy();
    expect(calls.some((c) => c.path.startsWith(ESTIMATE))).toBe(false);
    await pick("330000");
    expect((await screen.findByTestId("estimated-freight")).textContent).toContain("8.00");
    expect(screen.getByTestId("estimated-arrival").textContent).toBe("Fri, Dec 25 – Sat, Dec 26");
    expect(calls.some((c) => c.path === `${ESTIMATE}?regionCode=330000&items=7001%3A2&items=7002%3A1`)).toBe(true);
    expect(readShipRegion()).toBe("330000");
    fireEvent.change(screen.getByLabelText("Deliver to"), { target: { value: "440000" } });
    await waitFor(() => expect(calls.some((c) => c.path.includes("regionCode=440000"))).toBe(true));
  });

  it("达到包邮门槛显示包邮；币种不同或没有活动不算", async () => {
    rememberShipRegion("330106");
    render(<ShippingEstimateBox items={ITEMS} subtotal={cny("99.00")} freeShipping={FREE_OVER_99} />);
    expect((await screen.findByTestId("estimated-freight")).textContent).toBe("Free");
    expect(reachesFreeShipping(FREE_OVER_99, cny("98.99"))).toBe(false);
    expect(reachesFreeShipping(FREE_OVER_99, { amount: "200", currency: "USD" })).toBe(false);
    expect(reachesFreeShipping(null, cny("200"))).toBe(false);
  });

  it("不可配送显示原因；查询失败说明结算页会显示；没有实物不显示", async () => {
    rememberShipRegion("440000");
    routes.push({ path: ESTIMATE, body: { shippable: true, deliverable: false, reason: "该商品无法配送到此地址。" } });
    const { unmount } = render(<ShippingEstimateBox items={ITEMS} />);
    expect(await screen.findByText("该商品无法配送到此地址。")).toBeTruthy();
    unmount();
    routes.push({ path: ESTIMATE, status: 500, body: { code: "COMMON_INTERNAL", message: "x" } });
    const failed = render(<ShippingEstimateBox items={ITEMS} />);
    expect(await screen.findByText(/shown at checkout before you pay/)).toBeTruthy();
    failed.unmount();
    routes.push({ path: ESTIMATE, body: { shippable: false, deliverable: true } });
    render(<ShippingEstimateBox items={ITEMS} />);
    await waitFor(() => expect(screen.queryByTestId("shipping-estimate")).toBeNull());
  });

  it("可选到市：按市级代码试算；选回不指定城市用省级；直辖市不显示市（cn-#126）", async () => {
    routes.push(
      { path: "/api/buyer/v1/geo/regions", body: [...PROVINCES.body, { code: "310000", name: "上海市", level: 1 }] },
      { path: "/api/buyer/v1/geo/regions?parent=330000", body: [{ code: "330100", name: "杭州市", level: 2 }] },
      { path: "/api/buyer/v1/geo/regions?parent=310000", body: [{ code: "310101", name: "黄浦区", level: 3 }] },
    );
    render(<ShippingEstimateBox items={ITEMS} />);
    await pick("330000");
    const city = await screen.findByLabelText("City");
    fireEvent.change(city, { target: { value: "330100" } });
    await waitFor(() => expect(calls.some((c) => c.path.includes("regionCode=330100"))).toBe(true));
    expect((screen.getByLabelText("Deliver to") as HTMLSelectElement).value).toBe("330000");
    fireEvent.change(city, { target: { value: "" } });
    expect(readShipRegion()).toBe("330000");
    fireEvent.change(screen.getByLabelText("Deliver to"), { target: { value: "310000" } });
    expect(readShipRegion()).toBe("310000");
    expect(screen.queryByLabelText("City")).toBeNull();
    expect(calls.some((c) => c.path.includes("parent=310000"))).toBe(false);
  });

  it("日期来自顺丰才显示顺丰速运，按时效表估算的不显示（cn-#126）", async () => {
    rememberShipRegion("330100");
    routes.push({ path: ESTIMATE, body: { ...DELIVERABLE, latest: "2026-12-25", carrierCode: "SF" } });
    const { unmount } = render(<ShippingEstimateBox items={ITEMS} />);
    expect((await screen.findByTestId("estimated-arrival")).textContent).toBe("Estimated Dec 25");
    expect(screen.getByText("SF Express")).toBeTruthy();
    unmount();
    routes.push({ path: ESTIMATE, body: DELIVERABLE });
    render(<ShippingEstimateBox items={ITEMS} />);
    expect((await screen.findByTestId("estimated-arrival")).textContent).toBe("Fri, Dec 25 – Sat, Dec 26");
    expect(screen.queryByText("SF Express")).toBeNull();
  });

  it("已登录且没选过省份：用默认收货地址所在市", async () => {
    routes.push(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      {
        path: "/api/buyer/v1/addresses",
        body: [
          { id: "1", isDefault: false, address: { regionCode: "330106" } },
          { id: "2", isDefault: true, address: { regionCode: "440305" } },
        ],
      },
    );
    render(<ShippingEstimateBox items={ITEMS} />);
    expect(await screen.findByTestId("estimated-freight")).toBeTruthy();
    expect(readShipRegion()).toBe("440300");
  });

  it("记住省份：忽略格式不对的代码", () => {
    rememberShipRegion("330106");
    rememberShipRegion("94105");
    rememberShipRegion(undefined);
    expect(readShipRegion()).toBe("330100");
    // 直辖市没有市一级；省直辖县级市自己就是市一级
    rememberShipRegion("310101");
    expect(readShipRegion()).toBe("310000");
    rememberShipRegion("429004");
    expect(readShipRegion()).toBe("429004");
  });

  it("购物车：中国站按勾选商品试算并列出支付方式，美国站不变", async () => {
    rememberShipRegion("330000");
    routes.push(
      { path: "/api/buyer/v1/cart", body: cartPage() },
      { path: "/api/buyer/v1/site/payment-methods", body: ["WECHAT_PAY", "ALIPAY", "CARD"] },
    );
    const { unmount } = render(
      <SiteParamsProvider value={CN}>
        <CartView />
      </SiteParamsProvider>,
    );
    expect((await screen.findByTestId("estimated-freight")).textContent).toContain("8.00");
    expect((await screen.findByTestId("accepted-payments")).textContent).toBe("Pay withWeChat PayAlipay");
    expect(calls.find((c) => c.path.endsWith("/site/payment-methods"))?.clientType).toBe("web");
    unmount();
    calls.length = 0;
    render(<CartView />);
    await screen.findByTestId("cart-subtotal");
    expect(screen.queryByTestId("shipping-estimate")).toBeNull();
    expect(calls.some((c) => c.path.startsWith(ESTIMATE) || c.path.endsWith("/site/payment-methods"))).toBe(false);
  });

  it("支付方式取不到时不显示", async () => {
    render(<AcceptedPayments />);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/site/payment-methods"))).toBe(true));
    expect(screen.queryByTestId("accepted-payments")).toBeNull();
  });

  it("商品页：中国站按省份试算一件，美国站仍按邮编", async () => {
    rememberShipRegion("330000");
    const offer = { offerId: "7001", fulfillmentType: "PHYSICAL", purchasable: true, inStock: true, price: { unitPrice: cny("59.00") } };
    const page = { productId: "1", url: "/p/x", availability: "IN_STOCK", offers: [offer] } as unknown as ProductPage;
    const { unmount } = render(
      <SiteParamsProvider value={CN}>
        <BuyBox page={page} offer={offer as never} />
      </SiteParamsProvider>,
    );
    expect(await screen.findByTestId("estimated-freight")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("items=7001%3A1"))).toBe(true);
    expect(screen.queryByTestId("delivery-estimate")).toBeNull();
    unmount();
    render(<BuyBox page={page} offer={offer as never} />);
    expect(screen.getByTestId("delivery-estimate")).toBeTruthy();
  });

  it("商品页：中国站不显示发货地，缺省（美国站）照旧显示（cn-#109）", () => {
    const offer = { offerId: "7001", fulfillmentType: "PHYSICAL", purchasable: true, inStock: true, price: { unitPrice: cny("59.00") } };
    const page = { productId: "1", url: "/p/x", availability: "IN_STOCK", offers: [offer] } as unknown as ProductPage;
    const { unmount } = render(<BuyBox page={page} offer={offer as never} showShipsFrom={false} />);
    expect(screen.getByTestId("assurances")).toBeTruthy();
    expect(screen.queryByText("Ships from")).toBeNull();
    unmount();
    render(<BuyBox page={page} offer={offer as never} />);
    expect(screen.getByText("Ships from")).toBeTruthy();
  });
});
