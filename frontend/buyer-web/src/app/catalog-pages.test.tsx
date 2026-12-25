import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { serverFetchPublic } from "@/lib/api";
import { cardAspect } from "@/lib/card-image";
import CategoryPage, { generateMetadata } from "./c/[slug]/page";
import CategoriesPage, { dynamic as categoriesDynamic } from "./c/page";
import HomePage from "./page";
import SearchPage, { dynamic, generateMetadata as searchMetadata } from "./search/page";

vi.mock("@/lib/api", () => ({ serverFetchPublic: vi.fn() }));
const fetchPublic = vi.mocked(serverFetchPublic);

const usd = (amount: string) => ({ amount, currency: "USD" });
const item = { productId: "91", familyId: "9", slug: "steel-mug", title: "Steel Mug", minPrice: usd("12.00"), inStock: true };
const tree = [
  {
    id: "1",
    name: "Kitchen",
    slug: "kitchen",
    children: [{ id: "11", name: "Drinkware", slug: "drinkware", children: [] }],
  },
];
const result = {
  total: 1,
  page: 1,
  size: 24,
  items: [item],
  facets: [{ name: "Category", key: "category", buckets: [{ value: "11", label: "Drinkware", count: 1 }] }],
};

/** 按路径返回预设数据的服务端请求桩。 */
function serve(routes: Record<string, unknown>) {
  fetchPublic.mockImplementation(async (path: string) => {
    const hit = Object.entries(routes).find(([prefix]) => path.startsWith(prefix));
    if (!hit) throw new Error("unavailable");
    return hit[1] as never;
  });
}

const props = (slug: string, sp: Record<string, string> = {}) => ({
  params: Promise.resolve({ slug }),
  searchParams: Promise.resolve(sp),
});

describe("导购页面", () => {
  beforeEach(() => {
    fetchPublic.mockReset();
  });
  afterEach(cleanup);

  it("首页渲染楼层；接口不可用时降级为空态", async () => {
    serve({ "/api/buyer/v1/catalog/home": { page: "HOME", floors: [{ id: "3", type: "PRODUCT_LIST", title: "Top picks", items: [item] }] } });
    const { container } = render(await HomePage());
    expect(screen.getByRole("heading", { level: 1, name: "Always exploring. Making your world better." })).toBeTruthy();
    const site = JSON.parse(container.querySelector('script[type="application/ld+json"]')!.innerHTML);
    expect(site["@type"]).toBe("WebSite");
    expect(site.potentialAction.target.urlTemplate).toBe("http://localhost:8000/search?q={search_term_string}");
    expect(screen.getByRole("heading", { name: "Top picks" })).toBeTruthy();
    cleanup();

    serve({});
    render(await HomePage());
    expect(screen.getByText("New arrivals are on the way")).toBeTruthy();
  });

  it("中国站首页：没有品牌大图，分类入口后直接是商品，保障说明在商品下面；配了首屏文案就用配置的标语（cn-#112、#113）", async () => {
    const cats = [{ id: "1", name: "收纳", slug: "c", children: [{ id: "11", name: "桌面整理", slug: "c", image: "https://img.example/a.jpg", children: [] }] }];
    const routes = (hero?: unknown) => ({
      "/api/buyer/v1/catalog/home": { page: "HOME", hero, floors: [{ id: "3", type: "PRODUCT_LIST", title: "新品推荐", items: [item] }] },
      "/api/buyer/v1/catalog/categories": cats,
      "/api/buyer/v1/site/settings": { country: "CN", currency: "CNY", locale: "zh-CN" },
    });
    serve(routes());
    const { container } = render(await HomePage());
    expect(container.querySelector('img[src^="/brand/"]')).toBeNull();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("link", { name: "桌面整理" }).getAttribute("href")).toBe("/c/c-11");
    const grid = screen.getByRole("list", { name: "新品推荐" });
    expect(grid.className).toContain("lg:grid-cols-4");
    expect(screen.queryByTestId("cn-showcase")).toBeNull();
    expect(grid.compareDocumentPosition(screen.getByTestId("trust-strip")) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.queryByText("About VoyageSeek")).toBeNull();
    cleanup();

    serve(routes({ titleLine1: "年末", titleLine2: "上新", ctaLink: "/c/c-11" }));
    render(await HomePage());
    expect(screen.getByRole("heading", { level: 1, name: "年末上新" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Shop new arrivals" }).getAttribute("href")).toBe("/c/c-11");
  });

  it("中国站首页：第一个商品楼层恰好 5 件时按一大四小展示；楼层与顶层类目同名时给“查看全部”（cn-#113）", async () => {
    const five = Array.from({ length: 5 }, (_, i) => ({ ...item, productId: String(100 + i), title: `商品${i}`, lowestOfferId: "7", fulfillmentTypes: ["PHYSICAL"] }));
    serve({
      "/api/buyer/v1/catalog/home": {
        page: "HOME",
        floors: [
          { id: "3", type: "PRODUCT_LIST", title: "本季精选", items: five },
          { id: "4", type: "PRODUCT_LIST", title: "收纳", items: five },
        ],
      },
      "/api/buyer/v1/catalog/categories": [{ id: "1", name: "收纳", slug: "c", children: [] }],
      "/api/buyer/v1/site/settings": { country: "CN", currency: "CNY", locale: "zh-CN" },
    });
    const { container } = render(await HomePage());
    expect(screen.getAllByTestId("cn-showcase")).toHaveLength(1);
    expect(screen.getByRole("list", { name: "本季精选" })).toBe(screen.getByTestId("cn-showcase"));
    expect(container.querySelectorAll("[data-feature]")).toHaveLength(1);
    expect(container.querySelector("[data-feature]")!.textContent).toContain("商品0");
    const more = screen.getAllByRole("link", { name: /^View all:/ });
    expect(more).toHaveLength(1);
    expect(more[0].getAttribute("href")).toBe("/c/c-1");
    // 加购是图标按钮，读屏名称仍带商品名
    expect(screen.getAllByTestId("card-quick-add")[0].getAttribute("aria-label")).toContain("商品0");
  });

  it("商品卡图框：中国站正方形，美国站 4:5（cn-#112）", () => {
    expect(cardAspect("zh-CN")).toBe("aspect-square");
    expect(cardAspect("en-US")).toBe("aspect-[4/5]");
  });

  it("搜索页：不缓存、不收录；有关键词时查询并保留条件", async () => {
    expect(dynamic).toBe("force-dynamic");
    expect((await searchMetadata()).robots).toEqual({ index: false, follow: true });
    serve({ "/api/buyer/v1/catalog/search": result });
    render(await SearchPage({ searchParams: Promise.resolve({ q: "mug", category: "1", sort: "PRICE_ASC" }) }));
    expect(screen.getByRole("heading", { level: 1 }).textContent).toContain("mug");
    expect(fetchPublic.mock.calls[0][0]).toContain("q=mug");
    expect(fetchPublic.mock.calls[0][0]).toContain("categoryId=1");
    expect(screen.getByRole("link", { name: /Drinkware/ }).getAttribute("href")).toBe("/search?q=mug&category=11");
    expect(screen.getByRole("link", { name: /Steel Mug/ })).toBeTruthy();
  });

  it("搜索页：按活动筛选（Shop qualifying items，变更 iteration-5 #760）显示活动说明并在筛选与类目链接里保留", async () => {
    serve({ "/api/buyer/v1/catalog/search": { ...result, promotion: { id: "42", label: "Save $10 on $150+" } } });
    render(await SearchPage({ searchParams: Promise.resolve({ promotion: "42" }) }));
    expect(screen.getByRole("heading", { level: 1 }).textContent).toBe("Items in this promotion: Save $10 on $150+");
    expect(fetchPublic.mock.calls[0][0]).toContain("promotion=42");
    expect(screen.getByRole("link", { name: /Drinkware/ }).getAttribute("href")).toBe("/search?promotion=42&category=11");
    expect(screen.getByRole("link", { name: /Steel Mug/ })).toBeTruthy();
    cleanup();

    // 活动已结束 / 不存在：后端空结果且不带活动说明 → 明确告知，而不是“你在找什么”
    fetchPublic.mockReset();
    serve({ "/api/buyer/v1/catalog/search": { total: 0, page: 1, size: 24, items: [], facets: [] } });
    render(await SearchPage({ searchParams: Promise.resolve({ promotion: "43" }) }));
    expect(screen.getByText("This promotion is no longer available")).toBeTruthy();
    expect(screen.getByRole("heading", { level: 1 }).textContent).toBe("Search");
    cleanup();

    // 非数字 id 忽略，不发请求
    fetchPublic.mockReset();
    render(await SearchPage({ searchParams: Promise.resolve({ promotion: "abc" }) }));
    expect(screen.getByText("What are you looking for?")).toBeTruthy();
    expect(fetchPublic).not.toHaveBeenCalled();
  });

  it("搜索页：没有关键词时提示输入；接口不可用时提示稍后重试", async () => {
    render(await SearchPage({ searchParams: Promise.resolve({}) }));
    expect(screen.getByText("What are you looking for?")).toBeTruthy();
    expect(fetchPublic).not.toHaveBeenCalled();
    cleanup();

    serve({});
    render(await SearchPage({ searchParams: Promise.resolve({ q: "mug" }) }));
    expect(screen.getByText("Search is temporarily unavailable")).toBeTruthy();
  });

  it("全部类目页：列出一级与二级类目", async () => {
    expect(categoriesDynamic).toBe("force-dynamic");
    serve({ "/api/buyer/v1/catalog/categories": tree });
    render(await CategoriesPage());
    expect(screen.getByRole("link", { name: "Kitchen" }).getAttribute("href")).toBe("/c/kitchen-1");
    expect(screen.getByRole("link", { name: "Drinkware" }).getAttribute("href")).toBe("/c/drinkware-11");
    cleanup();

    serve({ "/api/buyer/v1/catalog/categories": [] });
    render(await CategoriesPage());
    expect(screen.getByText("No categories yet")).toBeTruthy();
    cleanup();

    serve({});
    render(await CategoriesPage());
    expect(screen.getByText("Categories are temporarily unavailable")).toBeTruthy();
  });

  it("类目列表页：面包屑、按类目查询、子类目链接", async () => {
    serve({ "/api/buyer/v1/catalog/categories": tree, "/api/buyer/v1/catalog/search": { ...result, facets: [] } });
    const { container } = render(await CategoryPage(props("drinkware-11", { page: "2" })));
    expect(screen.getByRole("heading", { level: 1, name: "Drinkware" })).toBeTruthy();
    const crumbs = JSON.parse(container.querySelector('script[type="application/ld+json"]')!.innerHTML);
    expect(crumbs["@type"]).toBe("BreadcrumbList");
    expect(crumbs.itemListElement.map((i: { name: string }) => i.name)).toEqual(["All categories", "Kitchen", "Drinkware"]);
    expect(crumbs.itemListElement[2].item).toBe("http://localhost:8000/c/drinkware-11");
    expect(screen.getByRole("navigation", { name: "Breadcrumb" }).textContent).toContain("Kitchen");
    expect(fetchPublic.mock.calls.find((c) => c[0].includes("/search"))![0]).toContain("categoryId=11");
    cleanup();

    serve({ "/api/buyer/v1/catalog/categories": tree, "/api/buyer/v1/catalog/search": result });
    render(await CategoryPage(props("kitchen-1")));
    expect(screen.getByRole("link", { name: /Drinkware/ }).getAttribute("href")).toBe("/c/drinkware-11");
  });

  it("类目列表页：canonical 只保留类目与页码，带筛选时 noindex", async () => {
    serve({ "/api/buyer/v1/catalog/categories": tree });
    const plain = await generateMetadata(props("drinkware-11", { page: "2" }));
    expect(plain.title).toBe("Drinkware");
    expect(plain.alternates?.canonical).toBe("/c/drinkware-11?page=2");
    expect(plain.robots).toBeUndefined();
    const filtered = await generateMetadata(props("drinkware-11", { sort: "NEWEST", brand: "7" }));
    expect(filtered.alternates?.canonical).toBe("/c/drinkware-11");
    expect(filtered.robots).toEqual({ index: false, follow: true });
    expect((await generateMetadata(props("nope-404"))).robots).toEqual({ index: false });
  });

  it("类目不存在返回 404；接口不可用时提示稍后重试", async () => {
    serve({ "/api/buyer/v1/catalog/categories": tree });
    await expect(CategoryPage(props("nope-404"))).rejects.toThrow();
    await expect(CategoryPage(props("no-id"))).rejects.toThrow();

    serve({});
    render(await CategoryPage(props("drinkware-11")));
    expect(screen.getByText("This category is temporarily unavailable")).toBeTruthy();
    cleanup();

    serve({ "/api/buyer/v1/catalog/categories": tree });
    render(await CategoryPage(props("drinkware-11")));
    expect(screen.getByText("This category is temporarily unavailable")).toBeTruthy();
  });
});
