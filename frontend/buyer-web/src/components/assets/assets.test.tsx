import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { viewsDeclined } from "@/lib/buyer-assets";
import { MAX_LOCAL_VIEWS, readLocalViews, rememberLocalView } from "@/lib/recent-views";
import { FavoriteButton, StockAlertButton } from "./product-asset-buttons";
import { RecentlyViewedFloor, RecentViewTracker } from "./recent-views";
import { SavedItems } from "./saved-items";

/** 切片 U1（变更 iteration-5 #205–#211）：详情页按钮、最近浏览（游客本地、同意、合并）、账号页。 */
const push = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ push, replace: vi.fn() }) }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

const SIGNED_IN: Route = { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "Ann" } };
const SIGNED_OUT: Route = { path: "/api/buyer/v1/auth/session", status: 401, body: { code: "AUTH_REQUIRED", message: "x" } };

const card = (over: Record<string, unknown> = {}) => ({
  productId: "91",
  title: "Steel Mug",
  url: "/p/steel-mug-9?v=91",
  price: { amount: "12.00", currency: "USD" },
  priceHidden: false,
  available: true,
  outOfStock: false,
  ...over,
});

function calledWith(method: string, part: string) {
  return calls.filter((c) => c.method === method && c.path.includes(part));
}

beforeEach(() => {
  routes = [];
  calls.length = 0;
  push.mockClear();
  window.localStorage.clear();
  document.cookie = "yy_consent=; Path=/; Max-Age=0";
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.includes(r.path));
      return new Response(JSON.stringify(hit?.body ?? {}), {
        status: hit?.status ?? 200,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("详情页按钮", () => {
  it("未登录点收藏去登录并带回跳地址，不调接口", async () => {
    routes = [SIGNED_OUT];
    render(<FavoriteButton productId="91" returnTo="/p/x-9" />);
    await waitFor(() => expect(calledWith("GET", "auth/session").length).toBe(1));
    await new Promise((r) => setTimeout(r));
    fireEvent.click(screen.getByTestId("favorite-button"));
    await waitFor(() => expect(push).toHaveBeenCalledWith("/login?next=%2Fp%2Fx-9"));
    expect(calledWith("PUT", "favorites").length).toBe(0);
  });

  it("登录后读取状态，点击在收藏与取消之间切换", async () => {
    routes = [SIGNED_IN, { path: "product-asset-state", body: { favorited: true, stockAlertWaiting: false } }];
    render(<FavoriteButton productId="91" returnTo="/p/x-9" />);
    await screen.findByText("Saved to favorites");
    fireEvent.click(screen.getByTestId("favorite-button"));
    await screen.findByText("Save to favorites");
    expect(calledWith("DELETE", "favorites/91").length).toBe(1);
    fireEvent.click(screen.getByTestId("favorite-button"));
    await screen.findByText("Saved to favorites");
    expect(calledWith("PUT", "favorites/91").length).toBe(1);
  });

  it("到货通知：说明只发一封；订阅后可取消；已有货时显示后端的提示", async () => {
    routes = [SIGNED_IN, { path: "product-asset-state", body: { favorited: false, stockAlertWaiting: false } }];
    render(<StockAlertButton productId="91" offerId="5" returnTo="/p/x-9" />);
    await waitFor(() => expect(calledWith("GET", "product-asset-state").length).toBe(1));
    expect(screen.getByText(/one email/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Email me when it's back" }));
    await screen.findByText("We'll email you when this item is back in stock.");
    expect(calledWith("POST", "stock-alerts")[0].body).toEqual({ productId: "91", offerId: "5" });
    fireEvent.click(screen.getByRole("button", { name: "Cancel alert" }));
    await screen.findByRole("button", { name: "Email me when it's back" });
    expect(calledWith("DELETE", "stock-alerts/5").length).toBe(1);

    routes = [
      SIGNED_IN,
      { method: "POST", path: "stock-alerts", status: 422, body: { code: "USER_STOCK_ALERT_NOT_AVAILABLE", message: "This item is in stock now." } },
    ];
    fireEvent.click(screen.getByRole("button", { name: "Email me when it's back" }));
    expect((await screen.findByRole("alert")).textContent).toContain("in stock now");
  });
});

describe("最近浏览", () => {
  it("游客写本地：同一商品只留最新，有上限；存储内容只有 id 与时间", async () => {
    for (let i = 1; i <= MAX_LOCAL_VIEWS + 5; i++) rememberLocalView(String(i));
    rememberLocalView("10");
    const local = readLocalViews();
    expect(local.length).toBe(MAX_LOCAL_VIEWS);
    expect(local[0].productId).toBe("10");
    expect(local.filter((v) => v.productId === "10").length).toBe(1);
    expect(Object.keys(local[0]).sort()).toEqual(["productId", "viewedAt"]);
  });

  it("本地内容被改坏时当作没有", () => {
    window.localStorage.setItem("yy_recent_views", "{not json");
    expect(readLocalViews()).toEqual([]);
    window.localStorage.setItem("yy_recent_views", JSON.stringify([{ productId: "x" }, { productId: "5", viewedAt: "2026-11-01T00:00:00Z" }]));
    expect(readLocalViews().map((v) => v.productId)).toEqual(["5"]);
  });

  it("游客浏览只写本地，不调账号接口", async () => {
    routes = [SIGNED_OUT];
    render(<RecentViewTracker productId="91" />);
    await waitFor(() => expect(readLocalViews().map((v) => v.productId)).toEqual(["91"]));
    expect(calledWith("POST", "recent-views").length).toBe(0);
  });

  it("登录后先合并本地并清空，再记录这次浏览", async () => {
    rememberLocalView("7");
    routes = [SIGNED_IN];
    render(<RecentViewTracker productId="91" />);
    await waitFor(() => expect(calledWith("POST", "recent-views").some((c) => c.body?.productId === "91")).toBe(true));
    const merge = calledWith("POST", "recent-views/merge")[0];
    expect((merge.body?.items as { productId: string }[])[0].productId).toBe("7");
    expect(readLocalViews()).toEqual([]);
  });

  it("合并失败时保留本地，下次再试", async () => {
    rememberLocalView("7");
    routes = [SIGNED_IN, { method: "POST", path: "recent-views/merge", status: 500, body: { code: "X", message: "x" } }];
    render(<RecentViewTracker productId="91" />);
    await waitFor(() => expect(calledWith("POST", "recent-views/merge").length).toBe(1));
    await waitFor(() => expect(calledWith("POST", "recent-views").length).toBeGreaterThan(1));
    expect(readLocalViews().map((v) => v.productId)).toEqual(["7"]);
  });

  it("拒绝分析类同意：不写、清掉已有的；还没决定不算拒绝", async () => {
    expect(viewsDeclined("")).toBe(false);
    rememberLocalView("7");
    document.cookie = "yy_consent=" + encodeURIComponent("v=cookie-v1&id=visitor-12345&a=0&d=0&t=1") + "; Path=/";
    expect(viewsDeclined(document.cookie)).toBe(true);
    routes = [SIGNED_OUT];
    render(<RecentViewTracker productId="91" />);
    await waitFor(() => expect(readLocalViews()).toEqual([]));
    expect(calledWith("POST", "recent-views").length).toBe(0);
  });

  it("首页楼层：游客按本地 id 取卡片；没有记录不显示", async () => {
    routes = [SIGNED_OUT, { path: "catalog/product-cards", body: { items: [card()] } }];
    const { unmount } = render(<RecentlyViewedFloor />);
    await waitFor(() => expect(calledWith("GET", "auth/session").length).toBe(1));
    expect(screen.queryByTestId("recently-viewed")).toBeNull();
    expect(calledWith("GET", "product-cards").length).toBe(0);
    unmount();

    rememberLocalView("91");
    render(<RecentlyViewedFloor title="Pick up where you left off" />);
    await screen.findByRole("heading", { name: "Pick up where you left off" });
    expect(screen.getByRole("link", { name: /Steel Mug/ }).getAttribute("href")).toBe("/p/steel-mug-9?v=91");
    expect(calledWith("GET", "product-cards?productIds=91").length).toBe(1);
  });

  it("首页楼层：登录取账号记录", async () => {
    routes = [SIGNED_IN, { path: "recent-views", body: { items: [{ product: card(), viewedAt: "2026-11-01T00:00:00Z" }] } }];
    render(<RecentlyViewedFloor />);
    await screen.findByRole("heading", { name: "Recently viewed" });
    expect(screen.getByText("$12.00")).toBeTruthy();
  });

  it("首页楼层：失效商品不展示，全部失效时整个楼层不显示（cn-#111）", async () => {
    const gone = card({ productId: "92", title: "Old Lamp", available: false, price: null });
    rememberLocalView("91");
    rememberLocalView("92");
    routes = [SIGNED_OUT, { path: "catalog/product-cards", body: { items: [gone, card()] } }];
    const { unmount } = render(<RecentlyViewedFloor />);
    await screen.findByText("Steel Mug");
    expect(screen.queryByText("Old Lamp")).toBeNull();
    unmount();
    calls.length = 0;
    routes = [SIGNED_OUT, { path: "catalog/product-cards", body: { items: [gone] } }];
    render(<RecentlyViewedFloor />);
    await waitFor(() => expect(calledWith("GET", "product-cards").length).toBe(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByTestId("recently-viewed")).toBeNull();
  });
});

describe("收藏与最近浏览页", () => {
  const data = (): Route[] => [
    {
      path: "account/favorites",
      body: {
        total: 2,
        page: 1,
        size: 24,
        items: [
          { product: card(), savedAt: "2026-11-01T00:00:00Z" },
          { product: card({ productId: "92", title: "Old Lamp", available: false, url: null, price: null }), savedAt: "2026-11-01T00:00:00Z" },
        ],
      },
    },
    {
      path: "account/stock-alerts",
      body: {
        total: 2,
        items: [
          { offerId: "5", status: "WAITING", product: card({ productId: "93", title: "Red Kettle", outOfStock: true }) },
          { offerId: "6", status: "CANCELLED", product: card({ productId: "94", title: "Blue Kettle" }) },
        ],
      },
    },
    { path: "account/recent-views", body: { items: [{ product: card({ productId: "95", title: "Pan" }) }, { product: card({ productId: "96", title: "Gone Pan", available: false }) }] } },
  ];

  it("失效商品标灰且没有链接；取消收藏、取消提醒与清空都调接口并刷新", async () => {
    routes = data();
    render(<SavedItems />);
    await screen.findByRole("heading", { name: "Favorites" });
    expect(screen.getByText("No longer available")).toBeTruthy();
    expect(screen.queryByRole("link", { name: /Old Lamp/ })).toBeNull();
    // 最近浏览里的失效商品不展示（cn-#111）
    expect(screen.getByText("Pan")).toBeTruthy();
    expect(screen.queryByText("Gone Pan")).toBeNull();
    expect(screen.getByText("Out of stock")).toBeTruthy();
    expect(screen.getByText(/you unsubscribed/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Cancel alert for Blue Kettle" })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "Remove Steel Mug from favorites" }));
    await waitFor(() => expect(calledWith("DELETE", "favorites/91").length).toBe(1));
    fireEvent.click(screen.getByRole("button", { name: "Cancel alert for Red Kettle" }));
    await waitFor(() => expect(calledWith("DELETE", "stock-alerts/5").length).toBe(1));
    fireEvent.click(screen.getByRole("button", { name: "Clear history" }));
    await waitFor(() => expect(calledWith("DELETE", "account/recent-views").length).toBe(1));
    await waitFor(() => expect(calledWith("GET", "account/favorites").length).toBeGreaterThan(3));
  });

  it("空状态", async () => {
    routes = [
      { path: "account/favorites", body: { total: 0, items: [] } },
      { path: "account/stock-alerts", body: { total: 0, items: [] } },
      { path: "account/recent-views", body: { items: [] } },
    ];
    render(<SavedItems />);
    await screen.findByText("No favorites yet");
    expect(screen.queryByRole("button", { name: "Clear history" })).toBeNull();
  });

  it("接口失败显示错误，可重试", async () => {
    routes = [{ path: "account/favorites", status: 500, body: { code: "X", message: "Something broke" } }];
    render(<SavedItems />);
    await screen.findByRole("button", { name: /try again|retry/i });
  });
});
