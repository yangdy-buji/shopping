import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { AddToCart } from "@/components/product/add-to-cart";
import {
  DeliveryEstimateBox,
  EstimatedPrice,
  limitText,
  maxQuantity,
} from "@/components/product/buy-box-estimates";
import { range } from "@/lib/delivery-range";
import { orderDetail } from "@/lib/trade.fixture";
import { OrderDetailView } from "./orders-view";
import { ReceiptView, sum } from "./receipt-view";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string }[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};
const usd = (amount: string) => ({ amount, currency: "USD" });

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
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
  try {
    window.localStorage.clear();
  } catch {
    // ignore
  }
});

describe("再次购买与收据（iteration-4 #335）", () => {
  const paid = orderDetail({
    status: "COMPLETED",
    statusText: "Delivered",
    actions: [
      { code: "REBUY", enabled: true },
      { code: "DOWNLOAD_RECEIPT", enabled: true },
    ],
  });

  it("再次购买加入购物车后跳到购物车；未能加入的商品列出标题", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid },
      { method: "POST", path: "/api/buyer/v1/orders/S1/rebuy", body: { added: 1, unavailableTitles: ["Old Filter"] } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Buy it again" }));
    expect(await screen.findByText("Added 1 item to your cart. Not available: Old Filter.")).toBeTruthy();
    expect(router.push).toHaveBeenCalledWith("/cart");
    expect(screen.getByRole("link", { name: "View receipt" }).getAttribute("href")).toBe("/orders/receipt/P1");
  });

  it("全部不可加入时只提示、不跳转；按钮只在后端给出可执行时显示", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid },
      { method: "POST", path: "/api/buyer/v1/orders/S1/rebuy", body: { added: 0, unavailableTitles: ["Old Filter"] } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Buy it again" }));
    expect(await screen.findByText("These items aren't available right now.")).toBeTruthy();
    expect(router.push).not.toHaveBeenCalled();
    cleanup();
    serve({ path: "/api/buyer/v1/orders/S1", body: orderDetail() });
    render(<OrderDetailView orderNo="S1" />);
    await screen.findByText("Payment pending");
    expect(screen.queryByRole("button", { name: "Buy it again" })).toBeNull();
    expect(screen.queryByRole("link", { name: "View receipt" })).toBeNull();
  });

  it("收据：商品、合计、优惠与已退款", async () => {
    serve({
      path: "/api/buyer/v1/orders/parents/P1/receipt",
      body: {
        receiptNo: "RP1",
        revision: 2,
        parentOrderNo: "P1",
        orderedAt: "2026-11-01T10:00:00Z",
        paidAt: "2026-11-01T10:01:00Z",
        paymentMethodBrief: "Visa •••• 4242",
        shipTo: { name: "Ann Buyer", line1: "500 Congress Ave", city: "Austin", state: "TX", zip: "73301" },
        orders: [
          {
            orderNo: "S1",
            lines: [{ itemId: "9", itemType: "GOODS", title: "Air Purifier", quantity: "1", unitPrice: usd("129.00"), payAmount: usd("124.00") }],
          },
        ],
        totals: {
          itemAmount: usd("129.00"),
          orderPromo: usd("5.00"),
          coupon: usd("0.00"),
          shippingDiscount: usd("0.00"),
          freight: usd("5.99"),
          tax: usd("9.35"),
          regulatoryFee: usd("0.00"),
          payAmount: usd("139.34"),
        },
        refunded: usd("20.00"),
      },
    });
    render(<ReceiptView parentOrderNo="P1" />);
    expect(await screen.findByText("Air Purifier")).toBeTruthy();
    expect(screen.getByText(/Receipt RP1 \(revised 2\)/)).toBeTruthy();
    const print = vi.fn();
    vi.stubGlobal("print", print);
    fireEvent.click(screen.getByRole("button", { name: "Print or save as PDF" }));
    expect(print).toHaveBeenCalled();
    // 收据带完整收货地址（含街道，买家验收）
    expect(screen.getByText(/500 Congress Ave/)).toBeTruthy();
    expect(screen.getByText("Savings")).toBeTruthy();
    expect(screen.getByText("Refunded")).toBeTruthy();
    expect(screen.getByText("Total paid")).toBeTruthy();
    expect(screen.queryByText("State fees")).toBeNull();
    expect(sum("5.00", "0.10", undefined, "0.20")).toBe("5.30");
  });
});

describe("详情页预估到手价、预计送达与限购（iteration-4 #332、#334）", () => {
  it("有优惠时展示到手价；需领券时为“领券后约”；无优惠不展示", async () => {
    serve({
      path: "/api/buyer/v1/offers/7001/price-estimate",
      body: { offerId: "7001", estimatedFinalPrice: usd("89.00"), hasDiscount: true, couponClaimRequired: true },
    });
    render(<EstimatedPrice offerId="7001" />);
    expect(await screen.findByText(/With coupon, about \$89\.00/)).toBeTruthy();
    expect(screen.getByText("Final price shown at checkout.")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/offers/7002/price-estimate", body: { offerId: "7002", hasDiscount: false } });
    render(<EstimatedPrice offerId="7002" />);
    await waitFor(() => expect(calls.some((c) => c.path.includes("7002/price-estimate"))).toBe(true));
    expect(screen.queryByTestId("estimated-price")).toBeNull();
  });

  it("按邮编查询预计送达；不可配送显示原因；邮编格式校验", async () => {
    serve({
      path: "/api/buyer/v1/offers/7001/delivery-estimate",
      body: { offerId: "7001", shippable: true, deliverable: true, earliest: "2026-11-06", latest: "2026-11-08", beforeCutoff: true },
    });
    render(<DeliveryEstimateBox offerId="7001" />);
    fireEvent.change(screen.getByLabelText("ZIP code"), { target: { value: "941" } });
    fireEvent.click(screen.getByRole("button", { name: "Check" }));
    expect(await screen.findByText("Enter a 5-digit ZIP code.")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("ZIP code"), { target: { value: "94105" } });
    fireEvent.click(screen.getByRole("button", { name: "Check" }));
    expect(await screen.findByText(/if you order today/)).toBeTruthy();
    expect(calls.some((c) => c.path.includes("zip=94105&quantity=1"))).toBe(true);

    serve({
      path: "/api/buyer/v1/offers/7001/delivery-estimate",
      body: { offerId: "7001", shippable: true, deliverable: false, reason: "This item can't be shipped to AK." },
    });
    fireEvent.click(screen.getByRole("button", { name: "Check" }));
    expect(await screen.findByText("This item can't be shipped to AK.")).toBeTruthy();
    expect(range("2026-11-06", "2026-11-06")).toBe("Fri, Nov 6");
  });

  it("先查到送达日期，再输入不完整的邮编：只显示格式错误，不再显示上一次的送达日期（staging 走查 B3-1）", async () => {
    serve({
      path: "/api/buyer/v1/offers/7001/delivery-estimate",
      body: { offerId: "7001", shippable: true, deliverable: true, earliest: "2026-11-06", latest: "2026-11-08", beforeCutoff: true },
    });
    render(<DeliveryEstimateBox offerId="7001" />);
    fireEvent.change(screen.getByLabelText("ZIP code"), { target: { value: "94107" } });
    fireEvent.click(screen.getByRole("button", { name: "Check" }));
    expect(await screen.findByText(/if you order today/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("ZIP code"), { target: { value: "9410" } });
    fireEvent.click(screen.getByRole("button", { name: "Check" }));
    expect(await screen.findByText("Enter a 5-digit ZIP code.")).toBeTruthy();
    expect(screen.queryByText(/if you order today/)).toBeNull();
    expect(screen.queryByText(/Fri, Nov 6/)).toBeNull();
  });

  it("数量框可以清空重输：输入期间允许为空，失焦或回车才提交并夹到 1 至上限（review 2026-12-19）", async () => {
    serve(
      { path: "/api/buyer/v1/purchase-limits", body: [] },
      { method: "POST", path: "/api/buyer/v1/cart/items", body: { version: 1, components: {}, messages: [] } },
    );
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    const input = (await screen.findByLabelText("Quantity", { selector: "input" })) as HTMLInputElement;
    // 清空后不立刻写回 1
    fireEvent.change(input, { target: { value: "" } });
    expect(input.value).toBe("");
    fireEvent.change(input, { target: { value: "5" } });
    fireEvent.blur(input);
    expect(input.value).toBe("5");
    // 空着失焦回到 1
    fireEvent.change(input, { target: { value: "" } });
    fireEvent.blur(input);
    expect(input.value).toBe("1");
    // 超过上限（默认 10）回车后夹到上限；非数字字符丢弃
    fireEvent.change(input, { target: { value: "9x9" } });
    expect(input.value).toBe("99");
    fireEvent.keyDown(input, { key: "Enter" });
    expect(input.value).toBe("10");
    // 输入后不失焦直接点加购（触屏点按钮不一定让输入框失焦）：按输入的数量加购
    fireEvent.change(input, { target: { value: "3" } });
    fireEvent.click(screen.getByRole("button", { name: "Add to cart" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.startsWith("/api/buyer/v1/cart/items"))).toBe(true));
    const post = vi.mocked(fetch).mock.calls.find((c) => (c[1] as RequestInit | undefined)?.method === "POST");
    expect(JSON.parse(String((post?.[1] as RequestInit).body))).toMatchObject({ offerId: "7001", quantity: "3" });
    expect(input.value).toBe("3");
  });

  it("限购：显示每人限购，数量上限随还可买变化；买满时不能加购", async () => {
    serve({ path: "/api/buyer/v1/purchase-limits", body: [{ offerId: "7001", perOrderMax: "5", perBuyerMax: "3", remaining: "2" }] });
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    expect(await screen.findByText("Limit 3 per customer (2 left for you)")).toBeTruthy();
    // 数量步进（VS Mall 改版 #629）：上限 = 还可买 2，加到 2 后“+”禁用
    const plus = screen.getByRole("button", { name: "Increase quantity" }) as HTMLButtonElement;
    expect((screen.getByRole("button", { name: "Decrease quantity" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(plus);
    expect((screen.getByLabelText("Quantity", { selector: "input" }) as HTMLInputElement).value).toBe("2");
    expect(plus.disabled).toBe(true);
    cleanup();
    serve({ path: "/api/buyer/v1/purchase-limits", body: [{ offerId: "7001", perBuyerMax: "3", remaining: "0" }] });
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    expect(await screen.findByText("You've reached the purchase limit for this item.")).toBeTruthy();
    expect((screen.getByRole("button", { name: "Add to cart" }) as HTMLButtonElement).disabled).toBe(true);
    expect(maxQuantity(null)).toBe(10);
    expect(limitText({ perOrderMax: "4" }, testT("product.buyBoxEstimates"))).toBe("Limit 4 per order");
    expect(limitText(null, testT("product.buyBoxEstimates"))).toBeNull();
  });
});
