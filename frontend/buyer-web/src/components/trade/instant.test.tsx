import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { orderDetail } from "@/lib/trade.fixture";
import { instantStage } from "./instant-panel";
import { OrderDetailView } from "./orders-view";

/** 同城即时配送（cn-#170）：订单页的骑手进度与联系骑手。 */
const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams(), usePathname: () => "/orders/S1" }));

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

const base = { stage: "PREPARING", delayed: false, canceling: false, storeName: "余杭店", distanceMeters: 1830, expectedReadyAt: "2027-01-03T10:00:00Z" };
const order = (instant: object, over: object = {}) => ({ path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "WAIT_SHIP", statusText: "Processing", actions: [], instant: { ...base, ...instant }, ...over } as never) });
const title = (name: string) => screen.findByRole("heading", { level: 1, name });

describe("订单页的即时配送", () => {
  it("备货中：写预计备好时间、门店与距离，不查物流也不给骑手电话", async () => {
    serve(order({}));
    render(<OrderDetailView orderNo="S1" />);
    expect(await title("Preparing")).toBeTruthy();
    const panel = screen.getByTestId("instant-panel");
    expect(panel.textContent).toContain("It should be ready by");
    expect(panel.textContent).toContain("From 余杭店, about 1.8 km away");
    expect(screen.queryByRole("button", { name: "Contact rider" })).toBeNull();
    expect(calls.some((c) => c.path.includes("/tracking") || c.path.includes("/packages"))).toBe(false);
  });

  it("一直没叫到骑手：说明可以继续等或取消", async () => {
    serve(order({ stage: "FINDING_RIDER", delayed: true }));
    render(<OrderDetailView orderNo="S1" />);
    expect(await title("Finding a rider")).toBeTruthy();
    expect(screen.getByText(/cancel for a full refund/)).toBeTruthy();
  });

  it("骑手接单后：点开才取电话；还没有时提示稍后再试", async () => {
    serve(order({ stage: "RIDER_ASSIGNED" }), { path: "/api/buyer/v1/orders/S1/rider", body: { found: false } });
    render(<OrderDetailView orderNo="S1" />);
    const contact = await screen.findByRole("button", { name: "Contact rider" });
    expect(calls.some((c) => c.path.endsWith("/rider"))).toBe(false);
    fireEvent.click(contact);
    expect(await screen.findByText(/isn't available yet/)).toBeTruthy();
    routes.push({ path: "/api/buyer/v1/orders/S1/rider", body: { found: true, name: "王", phone: "13900000000" } });
    fireEvent.click(contact);
    expect((await screen.findByRole("link", { name: "13900000000" })).getAttribute("href")).toBe("tel:13900000000");
  });

  it("取消处理中：说明在撤回骑手，不再给骑手电话", async () => {
    serve(order({ stage: "RIDER_ASSIGNED", canceling: true }));
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText(/We're recalling the rider/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Contact rider" })).toBeNull();
  });

  it("没送完时定时刷新，刷新失败保留页面；送到后停下", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    serve(order({ stage: "DELIVERING" }, { status: "SHIPPED" }));
    render(<OrderDetailView orderNo="S1" />);
    expect(await title("Out for delivery")).toBeTruthy();
    routes.push({ path: "/api/buyer/v1/orders/S1", status: 502, body: {} });
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(await title("Out for delivery")).toBeTruthy();
    routes.push(order({ stage: "DELIVERED" }, { status: "SHIPPED" }));
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(await title("Delivered")).toBeTruthy();
    const n = calls.length;
    await act(() => vi.advanceTimersByTimeAsync(90_000));
    expect(calls.length).toBe(n);
  });

  it("已完成、已取消与不认识的阶段用订单状态文案", () => {
    expect(instantStage({ ...base, stage: "DELIVERED" } as never, "COMPLETED")).toBeNull();
    expect(instantStage({ ...base, stage: "CANCELED" } as never, "WAIT_SHIP")).toBeNull();
    expect(instantStage({ ...base, stage: "NEW" } as never, "WAIT_SHIP")).toBeNull();
    expect(instantStage(undefined, "WAIT_SHIP")).toBeNull();
  });
});
