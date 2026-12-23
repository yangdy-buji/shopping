import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CardFavoriteButton } from "@/components/catalog/card-favorite-button";
import { HomeFloors } from "@/components/catalog/home-floors";
import { SearchResults } from "@/components/catalog/search-results";
import { BuyBox } from "@/components/product/buy-box";
import { ProductDetail } from "@/components/product/product-detail";
import { parseCriteria, type ItemCard } from "@/lib/catalog";
import { offerFixture, pageFixture } from "@/lib/product.fixture";
import { freeShippingAmount, freeShippingText, freeShippingTitle, parseAnnouncement, parseFreeShipping, type StoreFreeShipping } from "@/lib/site";
import { testT } from "@/test/i18n";
import { countText, HeaderActions } from "./header-actions";
import { ANNOUNCEMENT_DISMISS_KEY } from "./dismissible-bar";
import { AnnouncementBar, SiteHeader } from "./site-header";

let pathname = "/";
vi.mock("next/navigation", () => ({
  usePathname: () => pathname,
  // 页头搜索框监听站内跳转（路径与查询词）
  useSearchParams: () => new URLSearchParams(),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }),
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
});

const STANDARD_75: StoreFreeShipping = { threshold: { amount: "75.00", currency: "USD" }, standardOnly: true };
const ts = testT("lib.site");

describe("全店满额包邮（变更 iteration-5 #625）", () => {
  it("只认生效且金额合法的返回；只有 STANDARD 时标注标准配送", () => {
    expect(parseFreeShipping({ active: true, threshold: { amount: "75.00", currency: "USD" }, shippingMethods: ["STANDARD"] })).toEqual(STANDARD_75);
    expect(parseFreeShipping({ active: true, threshold: { amount: "50", currency: "USD" }, shippingMethods: [] })?.standardOnly).toBe(false);
    expect(parseFreeShipping({ active: false, shippingMethods: [] })).toBeNull();
    expect(parseFreeShipping({ active: true, threshold: { amount: "abc", currency: "USD" } })).toBeNull();
    expect(parseFreeShipping(undefined)).toBeNull();
  });

  it("文案：整数美元不带分，0 门槛为每单包邮", () => {
    expect(freeShippingAmount(STANDARD_75)).toBe("$75");
    expect(freeShippingAmount({ ...STANDARD_75, threshold: { amount: "74.50", currency: "USD" } })).toBe("$74.50");
    expect(freeShippingText(STANDARD_75, ts)).toBe("Free standard shipping on orders $75+");
    expect(freeShippingText({ ...STANDARD_75, standardOnly: false }, ts)).toBe("Free shipping on orders $75+");
    expect(freeShippingText({ ...STANDARD_75, threshold: { amount: "0.00", currency: "USD" } }, ts)).toBe("Free standard shipping on every order");
    expect(freeShippingTitle(STANDARD_75, ts)).toBe("Free shipping $75+");
  });

  it("接口路径在 OpenAPI 里", () => {
    const spec = JSON.parse(readFileSync(resolve(__dirname, "../../../../api-client/openapi/buyer.json"), "utf-8"));
    expect(spec.paths["/api/buyer/v1/site/free-shipping"]).toBeTruthy();
  });
});

describe("公告条与页头（#622、#623）", () => {
  it("配了公告就显示公告原文，没配就不显示公告条（不再拼包邮、退货、发货地，#1044）", () => {
    const { rerender, container } = render(<AnnouncementBar announcement={{ text: "春节期间照常发货" }} />);
    expect(screen.getByTestId("announcement-bar").textContent).toBe("春节期间照常发货");
    expect(screen.getByTestId("announcement-bar").querySelector("a")).toBeNull();
    rerender(<AnnouncementBar announcement={undefined} />);
    expect(screen.queryByTestId("announcement-bar")).toBeNull();
    expect(container.querySelector("[data-testid=announcement-wrap]")).toBeNull();
  });

  it("公告带链接时整句可点：站内路径不开新窗口，站外 https 新窗口打开", () => {
    render(<AnnouncementBar announcement={{ text: "年货节", link: "/c/festival" }} />);
    const inner = screen.getByTestId("announcement-bar").querySelector("a")!;
    expect(inner.getAttribute("href")).toBe("/c/festival");
    expect(inner.getAttribute("target")).toBeNull();
    cleanup();
    render(<AnnouncementBar announcement={{ text: "活动规则", link: "https://example.com/rules" }} />);
    const outer = screen.getByTestId("announcement-bar").querySelector("a")!;
    expect(outer.getAttribute("href")).toBe("https://example.com/rules");
    expect(outer.getAttribute("target")).toBe("_blank");
    expect(outer.getAttribute("rel")).toContain("noopener");
  });

  it("设置里的公告再守一遍：没有文字不显示，链接不是站内路径或 https 时只留文字", () => {
    expect(parseAnnouncement(null)).toBeUndefined();
    expect(parseAnnouncement({ text: "  " })).toBeUndefined();
    expect(parseAnnouncement({ text: " 公告 ", link: null })).toEqual({ text: "公告" });
    expect(parseAnnouncement({ text: "公告", link: "/help" })).toEqual({ text: "公告", link: "/help" });
    expect(parseAnnouncement({ text: "公告", link: "https://example.com" })).toEqual({ text: "公告", link: "https://example.com" });
    for (const bad of ["javascript:alert(1)", "http://example.com", "//evil.example", "/\\evil.example"]) {
      expect(parseAnnouncement({ text: "公告", link: bad })).toEqual({ text: "公告" });
    }
  });

  it("中国站页头不显示配送邮编、字标按配置（C5-2b）", () => {
    const site = { currency: "CNY", locale: "zh-CN", businessZone: "Asia/Shanghai", country: "CN", returnWindowDays: 7, taxInclusive: true, brandWordmark: "vsshop.cn", brandName: "VS Mall" }
    render(<SiteHeader categories={[]} site={site} />);
    expect(screen.queryByRole("button", { name: /ZIP/i })).toBeNull();
    expect([...document.querySelectorAll("header svg text")].map((t) => t.textContent)).toContain("vsshop.cn");
  });

  it("公告条可关闭：关闭后本浏览器记住同一内容，内容变了重新出现（#687）", async () => {
    window.localStorage.clear();
    const { unmount } = render(<AnnouncementBar announcement={{ text: "第一条公告" }} />);
    fireEvent.click(screen.getByRole("button", { name: "Dismiss announcement" }));
    expect(screen.queryByTestId("announcement-bar")).toBeNull();
    expect(window.localStorage.getItem(ANNOUNCEMENT_DISMISS_KEY)).toBe("第一条公告");
    unmount();
    // 再次访问：同一内容挂载后隐藏
    const again = render(<AnnouncementBar announcement={{ text: "第一条公告" }} />);
    await waitFor(() => expect(screen.queryByTestId("announcement-bar")).toBeNull());
    again.unmount();
    // 运营换了公告：重新显示
    render(<AnnouncementBar announcement={{ text: "第二条公告" }} />);
    expect(screen.getByTestId("announcement-bar").textContent).toBe("第二条公告");
    window.localStorage.clear();
  });

  it("存储不可用时公告照常显示、关闭只在本页生效", () => {
    const spy = vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    const set = vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    render(<AnnouncementBar announcement={{ text: "公告" }} />);
    expect(screen.getByTestId("announcement-bar")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Dismiss announcement" }));
    expect(screen.queryByTestId("announcement-bar")).toBeNull();
    spy.mockRestore();
    set.mockRestore();
  });

  it("结算与支付页用精简页头：不显示搜索框、邮编与类目导航，显示 Secure checkout（#809）", () => {
    pathname = "/checkout";
    render(<SiteHeader categories={[{ id: "1", name: "Apparel", slug: "apparel" }]} />);
    expect(screen.getByRole("link", { name: "VS Goods home" })).toBeTruthy();
    expect(screen.getByTestId("secure-checkout").textContent).toBe("Secure checkout");
    expect(screen.queryByRole("link", { name: "All categories" })).toBeNull();
    expect(screen.queryByRole("button", { name: /ZIP/i })).toBeNull();
    expect(screen.queryByRole("searchbox")).toBeNull();
    expect(screen.queryByRole("combobox")).toBeNull();
    cleanup();
    pathname = "/cart";
    render(<SiteHeader categories={[]} />);
    expect(screen.queryByTestId("secure-checkout")).toBeNull();
    expect(screen.getByRole("link", { name: "All categories" })).toBeTruthy();
  });

  it("标志链接、搜索框、顶层类目导航", () => {
    render(
      <SiteHeader
        categories={[
          { id: "1", name: "Apparel", slug: "apparel" },
          { id: "2", name: "Home & Living", slug: "home-living" },
        ]}
      />,
    );
    expect(screen.getByRole("link", { name: "VS Goods home" }).getAttribute("href")).toBe("/");
    expect(screen.getByRole("search")).toBeTruthy();
    const nav = within(screen.getByRole("navigation", { name: "Shop categories" }));
    expect(nav.getByRole("link", { name: "All categories" }).getAttribute("href")).toBe("/c");
    expect(nav.getByRole("link", { name: "Apparel" }).getAttribute("href")).toBe("/c/apparel-1");
  });

  it("购物车件数角标；取不到时不显示", async () => {
    routes = [{ path: "/api/buyer/v1/cart/count", body: { count: 2 } }];
    render(<HeaderActions label="Account" />);
    expect(await screen.findByRole("link", { name: "Cart, 2 items" })).toBeTruthy();
    expect(screen.getByTestId("header-cart-count").textContent).toBe("2");
    expect(screen.getByRole("link", { name: "Saved items" }).getAttribute("href")).toBe("/account/favorites");
    cleanup();
    routes = [];
    render(<HeaderActions label="Account" />);
    await waitFor(() => expect(calls.some((c) => c.path.includes("/cart/count"))).toBe(true));
    expect(screen.getByRole("link", { name: "Cart" })).toBeTruthy();
    expect(screen.queryByTestId("header-cart-count")).toBeNull();
    expect(countText(150)).toBe("99+");
    expect(countText(0)).toBeUndefined();
  });
});

describe("商品卡收藏（#627）", () => {
  it("登录时收藏 / 取消；未登录（401）去登录页", async () => {
    routes = [
      { method: "PUT", path: "/api/buyer/v1/account/favorites/91", status: 204 },
      { method: "DELETE", path: "/api/buyer/v1/account/favorites/91", status: 204 },
    ];
    render(<CardFavoriteButton productId="91" title="Steel Mug" />);
    fireEvent.click(screen.getByRole("button", { name: "Save Steel Mug" }));
    const saved = await screen.findByRole("button", { name: "Remove Steel Mug from saved items" });
    expect(saved.getAttribute("aria-pressed")).toBe("true");
    fireEvent.click(saved);
    expect(await screen.findByRole("button", { name: "Save Steel Mug" })).toBeTruthy();
    expect(calls.filter((c) => c.path.endsWith("/favorites/91")).map((c) => c.method)).toEqual(["PUT", "DELETE"]);
    cleanup();

    const location = { pathname: "/c/kitchen-1", search: "?page=2", href: "" };
    vi.stubGlobal("location", location);
    routes = [{ method: "PUT", path: "/api/buyer/v1/account/favorites/91", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } }];
    render(<CardFavoriteButton productId="91" title="Steel Mug" />);
    fireEvent.click(screen.getByRole("button", { name: "Save Steel Mug" }));
    await waitFor(() => expect(location.href).toBe(`/login?next=${encodeURIComponent("/c/kitchen-1?page=2")}`));
  });
});

const usd = (amount: string) => ({ amount, currency: "USD" });
const mug: ItemCard = { productId: "91", familyId: "9", slug: "steel-mug", title: "Steel Mug", minPrice: usd("12.00"), inStock: true };

describe("首页楼层与列表（#626、#628）", () => {
  it("后端默认新品楼层（id 0、无标题）显示 New arrivals", () => {
    render(<HomeFloors floors={[{ id: "0", type: "PRODUCT_LIST", items: [mug] }]} />);
    expect(screen.getByRole("heading", { level: 2, name: "New arrivals" })).toBeTruthy();
    expect(screen.getByRole("list", { name: "New arrivals" })).toBeTruthy();
  });

  it("已选条件逐个可移除；列表每行 3 个", () => {
    const criteria = parseCriteria({ q: "mug", brand: "7", minPrice: "10", maxPrice: "50", inStock: "true", sort: "PRICE_ASC" });
    render(
      <SearchResults
        result={{ total: 1, items: [mug], facets: [{ name: "Brand", key: "brand", buckets: [{ value: "7", label: "Acme", count: 1 }] }] }}
        criteria={criteria}
        basePath="/search"
        categoryLink={(id) => id}
      />,
    );
    const chips = within(screen.getByRole("list", { name: "Active filters" }));
    expect(chips.getByRole("link", { name: /Acme/ }).getAttribute("href")).toBe("/search?q=mug&minPrice=10&maxPrice=50&inStock=true&sort=PRICE_ASC");
    expect(chips.getByRole("link", { name: /\$10 – \$50/ }).getAttribute("href")).toBe("/search?q=mug&brand=7&inStock=true&sort=PRICE_ASC");
    expect(chips.getByRole("link", { name: /In stock only/ }).getAttribute("href")).toBe("/search?q=mug&brand=7&minPrice=10&maxPrice=50&sort=PRICE_ASC");
    expect(screen.getByTestId("filters-toggle").textContent).toContain("3");
    expect(screen.getByRole("list", { name: "Products" }).className).toContain("lg:grid-cols-4");
    // 排序表单保留其他条件
    const sortForm = screen.getByLabelText("Sort by").closest("form")!;
    const hidden = [...sortForm.querySelectorAll("input[type=hidden]")].map((i) => `${(i as HTMLInputElement).name}=${(i as HTMLInputElement).value}`);
    expect(hidden).toEqual(["q=mug", "brand=7", "minPrice=10", "maxPrice=50", "inStock=true"]);
  });
});

describe("详情页购买卡片（#629）", () => {
  it("包邮项只在有全店包邮时显示；保障四项来自商品数据", () => {
    const { rerender } = render(<BuyBox page={pageFixture()} offer={offerFixture()} freeShipping={STANDARD_75} />);
    const list = within(screen.getByTestId("assurances"));
    expect(list.getByText("Free standard shipping on orders $75+")).toBeTruthy();
    expect(list.getByText("30-day returns, free return shipping")).toBeTruthy();
    expect(list.getByText("Secure checkout")).toBeTruthy();
    expect(list.getByText("Sold by")).toBeTruthy();
    rerender(<BuyBox page={pageFixture()} offer={offerFixture()} />);
    expect(screen.queryByText("Free standard shipping on orders $75+")).toBeNull();
  });

  it("包邮只在购买区保障清单出现一次（价格旁不再重复），“配送与退货”卡片写明包邮与退货", () => {
    const { rerender } = render(<ProductDetail page={pageFixture()} freeShipping={STANDARD_75} />);
    expect(screen.queryByTestId("free-shipping-note")).toBeNull();
    expect(within(screen.getByTestId("assurances")).getByText("Free standard shipping on orders $75+")).toBeTruthy();
    const card = screen.getByRole("region", { name: "Shipping & returns" });
    expect(card.textContent).toContain("Free standard shipping on orders $75+");
    expect(card.textContent).toContain("Returns accepted within 30 days of delivery.");
    rerender(<ProductDetail page={pageFixture()} />);
    expect(screen.queryByText("Free standard shipping on orders $75+")).toBeNull();
  });
});

describe("首页圆形类目入口（验收跟进）", () => {
  it("顶层类目有带图子类目时展开为子类目，否则用顶层自身；只取有图的", async () => {
    const { categoryEntries } = await import("@/lib/catalog");
    const node = (id: string, name: string, image?: string, children: unknown[] = []) =>
      ({ id, name, slug: name.toLowerCase(), image, children }) as never;
    const entries = categoryEntries([
      node("1", "Apparel", "a.webp", [node("11", "Knitwear", "k.webp"), node("12", "Bottoms", undefined)]),
      node("2", "Home", "h.webp", []),
      node("3", "Gifts", undefined, []),
    ]);
    expect(entries.map((c) => c.name)).toEqual(["Knitwear", "Home"]);
  });
});
