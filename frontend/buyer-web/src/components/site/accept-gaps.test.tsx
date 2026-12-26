import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { usePurchaseLimit } from "@/components/product/buy-box-estimates";
import { SocialIdentities } from "@/components/account/social-identities";
import { DeliveryZip } from "./delivery-zip";
import { rememberDeliveryZip } from "@/lib/delivery-zip";
import { hiddenOn, MobileTabBar } from "./mobile-tab-bar";

let pathname = "/";
vi.mock("next/navigation", () => ({
  usePathname: () => pathname,
  useSearchParams: () => new URLSearchParams(),
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string }[] = [];

beforeEach(() => {
  pathname = "/";
  routes = [];
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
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
  vi.restoreAllMocks();
  try {
    window.localStorage.clear();
  } catch {
    // jsdom 无存储时忽略
  }
});

describe("限购路径（变更 iteration-5 #346）", () => {
  it("请求的路径就是 OpenAPI 里的路径", () => {
    const spec = JSON.parse(readFileSync(resolve(__dirname, "../../../../api-client/openapi/buyer.json"), "utf-8"));
    expect(spec.paths["/api/buyer/v1/purchase-limits"]).toBeTruthy();
    expect(spec.paths["/api/buyer/v1/cart/purchase-limits"]).toBeUndefined();
  });

  function Probe() {
    const limit = usePurchaseLimit("7001");
    return <span>{limit ? "has limit" : "no limit"}</span>;
  }

  it("真实路径取到限购", async () => {
    routes = [{ path: "/api/buyer/v1/purchase-limits", body: [{ offerId: "7001", perBuyerMax: "3", remaining: "2" }] }];
    render(<Probe />);
    expect(await screen.findByText("has limit")).toBeTruthy();
  });

  it("404 不再被静默吞掉，页面退回默认", async () => {
    const error = vi.spyOn(console, "error").mockImplementation(() => undefined);
    render(<Probe />);
    await waitFor(() => expect(error).toHaveBeenCalled());
    expect(String(error.mock.calls[0][0])).toContain("purchase-limits");
    expect(screen.getByText("no limit")).toBeTruthy();
  });
});

describe("手机底部标签栏（变更 iteration-5 #334）", () => {
  it("四个入口，只在手机显示，未读角标在“我的”", async () => {
    routes = [
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "Ann" } },
      { path: "/api/buyer/v1/inbox/unread-count", body: { unread: 3 } },
    ];
    pathname = "/cart";
    render(<MobileTabBar />);
    expect(await screen.findByLabelText("3 unread messages")).toBeTruthy();
    const nav = screen.getByRole("navigation", { name: "Main" });
    expect(nav.className).toContain("md:hidden");
    for (const label of ["Home", "Categories", "Cart"]) {
      expect(screen.getByRole("link", { name: label })).toBeTruthy();
    }
    expect(screen.getByRole("link", { name: "Cart" }).getAttribute("aria-current")).toBe("page");
    expect(screen.getByRole("link", { name: "Categories" }).getAttribute("aria-current")).toBeNull();
  });

  it("未登录不请求未读数", async () => {
    render(<MobileTabBar />);
    await waitFor(() => expect(calls.some((c) => c.path.includes("/auth/session"))).toBe(true));
    expect(calls.some((c) => c.path.includes("unread-count"))).toBe(false);
  });

  it("结算与支付页不显示", () => {
    expect(hiddenOn("/checkout/abc")).toBe(true);
    expect(hiddenOn("/pay")).toBe(true);
    expect(hiddenOn("/cart")).toBe(false);
    pathname = "/checkout/x";
    const { container } = render(<MobileTabBar />);
    expect(container.querySelector("nav")).toBeNull();
  });
});

describe("顶栏配送邮编（变更 iteration-5 #334）", () => {
  it("保存到与商品页相同的键；非法邮编不保存", () => {
    render(<DeliveryZip />);
    fireEvent.click(screen.getByRole("button", { name: "Set delivery ZIP" }));
    const input = screen.getByLabelText("Delivery ZIP code");
    fireEvent.change(input, { target: { value: "941" } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(screen.queryByRole("button", { name: /Deliver to/ })).toBeNull();
    // 不合格时提示，不再静默（买家验收）
    expect(screen.getByRole("alert").textContent).toBe("Enter a 5-digit ZIP code.");
    fireEvent.change(input, { target: { value: "94107" } });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));
    expect(screen.getByRole("button", { name: "Deliver to 94107" })).toBeTruthy();
    expect(window.localStorage.getItem("shop.deliveryZip")).toBe("94107");
    // 结算页选定地址后同步到顶栏
    act(() => rememberDeliveryZip("10001-1234"));
    expect(screen.getByRole("button", { name: "Deliver to 10001" })).toBeTruthy();
  });
});

describe("解绑社交登录（变更 iteration-5 #333）", () => {
  it("没有绑定不显示；解绑后从列表消失", async () => {
    routes = [
      { method: "DELETE", path: "/api/buyer/v1/auth/social/identities/GOOGLE", status: 204 },
      { path: "/api/buyer/v1/auth/social/identities", body: [{ provider: "GOOGLE", boundAt: "2026-11-01T00:00:00Z" }] },
    ];
    render(<SocialIdentities />);
    fireEvent.click(await screen.findByRole("button", { name: "Remove" }));
    await waitFor(() => expect(screen.queryByText("Google sign-in")).toBeNull());
    expect(calls.some((c) => c.method === "DELETE" && c.path.endsWith("/GOOGLE"))).toBe(true);
  });

  it("接口没有绑定时什么都不渲染", async () => {
    routes = [{ path: "/api/buyer/v1/auth/social/identities", body: [] }];
    const { container } = render(<SocialIdentities />);
    await waitFor(() => expect(calls.length).toBeGreaterThan(0));
    expect(container.textContent).toBe("");
  });
});
