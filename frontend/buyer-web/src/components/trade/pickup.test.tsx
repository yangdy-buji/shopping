import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import PickupPage, { generateMetadata } from "@/app/pickup/[token]/page";
import { orderDetail } from "@/lib/trade.fixture";
import { OrderDetailView } from "./orders-view";
import { pickupTitleKey } from "./pickup-panel";
import { PickupScan } from "./pickup-scan";

/** 到店自提（cn-#144）：订单页的门店与取货码、扫包裹标签自助取走。 */
const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams(), usePathname: () => "/pickup/T1" }));
vi.mock("qrcode", () => ({ default: { toString: vi.fn(async (t: string) => `<svg data-token="${t}"></svg>`) } }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string }[] = [];
const serve = (...r: Route[]) => {
  routes = [{ path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } }, ...r];
};

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal("fetch", vi.fn(async (url: string, init: RequestInit) => {
    const method = init?.method ?? "GET";
    const path = String(url);
    calls.push({ method, path });
    const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
    return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
      status: hit?.status ?? (hit ? 200 : 404),
      headers: { "content-type": "application/json" },
    });
  }));
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const store = {
  storeName: "余杭店",
  storeAddress: "浙江省杭州市余杭区文一西路 1 号",
  storePhone: "0571-88880000",
  businessHours: { MONDAY: ["09:00-21:00"], TUESDAY: ["09:00-21:00"] },
  staffedHours: { MONDAY: ["10:00-18:00"] },
  closedDates: ["2027-01-01"],
  note: "一楼货架",
  refunding: false,
  cancelWaitingForStore: false,
  selfService: true,
};
const ready = { ...store, status: "READY_FOR_PICKUP", pickupNo: "A-0012", packageCount: 2, holdUntil: "2027-01-05T10:00:00Z" };
const order = (pickup: object, over: object = {}) => orderDetail({ status: "WAIT_SHIP", statusText: "Awaiting pickup", actions: [], pickup, ...over } as never);
const CODE = { pickupNo: "A-0012", token: "QR1", code: "12345678", expiresAt: "2027-01-01T00:01:30Z", refreshAfterSeconds: 60 };

describe("订单页", () => {
  it("备货中：显示门店与预计备好时间，没有取货码、收货地址和物流", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...store, status: "PENDING_PICKUP_PREP", expectedReadyAt: "2027-01-03T10:00:00Z" }) });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { level: 1, name: "Preparing" })).toBeTruthy();
    const panel = screen.getByTestId("pickup-panel");
    expect(panel.textContent).toContain("Expected ready by");
    for (const text of ["余杭店", "文一西路 1 号", "0571-88880000", "09:00-21:00", "10:00-18:00", "2027-01-01", "一楼货架"]) expect(panel.textContent).toContain(text);
    expect(screen.queryByRole("button", { name: "Show pickup code" })).toBeNull();
    expect(calls.some((c) => c.path.includes("/tracking") || c.path.includes("/packages"))).toBe(false);
  });

  it("待取货：点开才取码，到时换新；取不到时停下并刷新订单", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order(ready) }, { path: "/api/buyer/v1/orders/S1/pickup-code", body: CODE });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { level: 1, name: "Ready for pickup" })).toBeTruthy();
    expect(screen.getByText("Pickup number A-0012")).toBeTruthy();
    expect(screen.getByText(/Pick up by/)).toBeTruthy();
    const codeCalls = () => calls.filter((c) => c.path.endsWith("/pickup-code")).length;
    expect(codeCalls()).toBe(0);
    vi.useFakeTimers({ shouldAdvanceTime: true });
    fireEvent.click(screen.getByRole("button", { name: "Show pickup code" }));
    expect((await screen.findByTestId("pickup-code")).textContent).toContain("12345678");
    expect(screen.getByRole("img", { name: "Pickup QR code" }).innerHTML).toContain("QR1");
    expect(codeCalls()).toBe(1);
    await act(() => vi.advanceTimersByTimeAsync(60_500));
    expect(codeCalls()).toBe(2);
    routes.push({ path: "/api/buyer/v1/orders/S1/pickup-code", status: 409, body: { code: "FUL_PICKUP_NOT_ALLOWED", message: "Not ready." } });
    const loads = calls.filter((c) => c.path.endsWith("/orders/S1")).length;
    await act(() => vi.advanceTimersByTimeAsync(60_500));
    expect(await screen.findByText("Not ready.")).toBeTruthy();
    await waitFor(() => expect(calls.filter((c) => c.path.endsWith("/orders/S1")).length).toBeGreaterThan(loads));
    await act(() => vi.advanceTimersByTimeAsync(130_000));
    expect(codeCalls()).toBe(3);
  });

  it("有差价时提示到店补差价", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, selfService: false, dueAmount: "3.20" }) });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText(/Pay the ¥3\.20 difference/)).toBeTruthy();
  });

  it("断网时保留旧码，稍后重试", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order(ready) }, { path: "/api/buyer/v1/orders/S1/pickup-code", body: CODE });
    render(<OrderDetailView orderNo="S1" />);
    vi.useFakeTimers({ shouldAdvanceTime: true });
    fireEvent.click(await screen.findByRole("button", { name: "Show pickup code" }));
    await screen.findByTestId("pickup-code");
    routes.push({ path: "/api/buyer/v1/orders/S1/pickup-code", status: 502, body: { code: "COMMON_INTERNAL", message: "Offline." } });
    await act(() => vi.advanceTimersByTimeAsync(60_500));
    expect(await screen.findByText("Offline.")).toBeTruthy();
    expect(screen.getByTestId("pickup-code").textContent).toContain("12345678");
    routes.pop();
    await act(() => vi.advanceTimersByTimeAsync(10_500));
    await waitFor(() => expect(screen.queryByText("Offline.")).toBeNull());
  });

  it("截单前写明取消时限；截单后不给取消并说明原因", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, cancelUntil: "2099-01-01T00:00:00Z" }) });
    const view = render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText(/You can cancel until/)).toBeTruthy();
    view.unmount();
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: order({ ...ready, cancelUntil: "2020-01-01T00:00:00Z" }, { actions: [{ code: "CANCEL_AFTER_PAY", enabled: false, reason: "The store has already ordered your items." }] }),
    });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText("The store has already ordered your items.")).toBeTruthy();
    expect(screen.queryByText(/You can cancel until/)).toBeNull();
    expect(screen.queryByTestId("order-more")).toBeNull();
  });

  it("逾期未取已结案：标题用订单状态，写明不退款，不写已取货", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, status: "DELIVERED", closedUncollectedAt: "2027-01-04T10:00:00Z" }, { status: "SHIPPED", statusText: "Not picked up" }) });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { level: 1, name: "Not picked up" })).toBeTruthy();
    expect(screen.getByText(/wasn't picked up in time\. It isn't refunded/)).toBeTruthy();
    expect(screen.queryByText(/^Picked up/)).toBeNull();
    expect(screen.queryByRole("button", { name: "Show pickup code" })).toBeNull();
  });

  it("申请取消后等门店确认：写明在等门店，不再给取货码；取消前的提问也写明", async () => {
    const cancel = { code: "CANCEL_AFTER_PAY", enabled: true, deadline: "2099-01-01T00:00:00Z" };
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, selfService: false, cancelNeedsStoreCheck: true }, { actions: [cancel] }) }, { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", body: {} });
    render(<OrderDetailView orderNo="S1" />);
    // 取消收在“更多”里，默认不露出
    const more = (await screen.findByTestId("order-more")) as HTMLDetailsElement;
    expect(more.open).toBe(false);
    expect(within(more).getByText(/^Cancel/)).toBeTruthy();
    fireEvent.click(within(more).getByText("More"));
    fireEvent.click(within(more).getByText(/^Cancel/));
    expect(await screen.findByText(/Cancel this order\? You'll get a full refund once the store confirms/)).toBeTruthy();
    routes.push({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, refunding: true, cancelWaitingForStore: true }) });
    fireEvent.click(screen.getByRole("button", { name: /^Yes/ }));
    await waitFor(() => expect(screen.getAllByText(/Cancellation requested\./).length).toBeGreaterThan(0));
    expect(screen.queryByRole("button", { name: "Show pickup code" })).toBeNull();
  });

  it("刚申请取消、门店确认标记还没写上：不再催取货、不给取货码，直接写明在等门店", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, cancelNeedsStoreCheck: true, cancelUntil: "2099-01-01T00:00:00Z" }, { progress: "CANCELLATION_IN_PROGRESS" }) });
    render(<OrderDetailView orderNo="S1" />);
    const panel = await screen.findByTestId("pickup-panel");
    expect(panel.textContent).toContain("Cancellation requested.");
    expect(panel.textContent).not.toContain("You can cancel until");
    expect(screen.queryByRole("button", { name: "Show pickup code" })).toBeNull();
  });

  it("已取货：显示取货时间；标题只在备货、待取、已取时改写", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: order({ ...ready, status: "DELIVERED", pickedUpAt: "2027-01-04T10:00:00Z" }, { status: "SHIPPED" }) });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { level: 1, name: "Picked up" })).toBeTruthy();
    expect(screen.getByText(/^Picked up Jan/)).toBeTruthy();
    expect(pickupTitleKey("CANCELLED", "CLOSED")).toBeNull();
    expect(pickupTitleKey(undefined, "WAIT_PAY")).toBeNull();
    expect(pickupTitleKey(undefined, "WAIT_SHIP")).toBe("preparing");
    expect(pickupTitleKey("CANCELLED", "WAIT_SHIP")).toBeNull();
  });
});

describe("扫包裹标签", () => {
  const scanned = { orderNo: "S1", pickupNo: "A-0012", packageCount: 1, items: [{ title: "保温杯", quantity: "2" }], storeName: "余杭店", storePhone: "0571-88880000", staffedHours: store.staffedHours };

  it("打开只核对，确认后才取走", async () => {
    serve({ path: "/api/buyer/v1/pickups/T1", body: scanned }, { method: "POST", path: "/api/buyer/v1/pickups/T1/confirm", body: { ...scanned, pickedUpAt: "2027-01-04T10:00:00Z" } });
    render(await PickupPage({ params: Promise.resolve({ token: "T1" }) }));
    expect(await screen.findByText("A-0012")).toBeTruthy();
    expect(screen.getByText("保温杯 × 2")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "Confirm pickup" }));
    expect(await screen.findByRole("heading", { name: "Picked up. Thank you!" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "View order" }).getAttribute("href")).toBe("/orders/S1");
    expect((await generateMetadata()).robots).toEqual({ index: false });
  });

  it("不能自助时写明原因与店员时间，没有确认按钮；确认时被拒会更新原因", async () => {
    serve({ path: "/api/buyer/v1/pickups/T1", body: scanned }, { method: "POST", path: "/api/buyer/v1/pickups/T1/confirm", status: 409, body: { code: "FUL_PICKUP_NOT_ALLOWED", message: "Ask staff." } });
    render(<PickupScan token="T1" />);
    const button = await screen.findByRole("button", { name: "Confirm pickup" });
    routes.push({ path: "/api/buyer/v1/pickups/T1", body: { ...scanned, block: "OVER_LIMIT" } });
    fireEvent.click(button);
    expect(await screen.findByText("Ask staff.")).toBeTruthy();
    const block = await screen.findByTestId("pickup-block");
    expect(block.textContent).toContain("because of its amount");
    expect(block.textContent).toContain("Please ask the staff");
    expect(block.textContent).toContain("10:00-18:00");
    expect(screen.queryByRole("button", { name: "Confirm pickup" })).toBeNull();
  });

  it("门店没开门时写明营业时间", async () => {
    serve({ path: "/api/buyer/v1/pickups/T1", body: { ...scanned, block: "STORE_CLOSED", businessHours: { MONDAY: ["09:00-21:00"] } } });
    render(<PickupScan token="T1" />);
    expect((await screen.findByTestId("pickup-block")).textContent).toContain("09:00-21:00");
  });

  it("标签无效或不是自己的包裹：只显示后端提示", async () => {
    serve({ path: "/api/buyer/v1/pickups/T1", status: 403, body: { code: "FUL_PICKUP_NOT_YOURS", message: "This isn't your package." } });
    render(<PickupScan token="T1" />);
    expect(await screen.findByText("This isn't your package.")).toBeTruthy();
    expect(screen.getByText(/Check the pickup number/)).toBeTruthy();
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByRole("link", { name: "Your orders" }).getAttribute("href")).toBe("/orders");
    expect(screen.queryByText("A-0012")).toBeNull();
  });

  it("标签已失效：不让买家去找别的包裹", async () => {
    serve({ path: "/api/buyer/v1/pickups/T1", status: 422, body: { code: "FUL_PICKUP_LABEL_INVALID", message: "This parcel label is no longer valid." } });
    render(<PickupScan token="T1" />);
    expect(await screen.findByText("This parcel label is no longer valid.")).toBeTruthy();
    expect(screen.queryByText(/Check the pickup number/)).toBeNull();
  });
});
