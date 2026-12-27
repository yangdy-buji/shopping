import { afterEach, describe, expect, it, vi } from "vitest";
import {
  catalogApi,
  categoryHref,
  categoryIdFromSlug,
  findCategoryPath,
  hasRefinements,
  hasStrikePrice,
  MAX_PAGE,
  parseCriteria,
  productHref,
  toApiQuery,
  toQuery,
} from "./catalog";

describe("划线价", () => {
  it("只在高于现价时展示；为空、为 0、等于或低于现价都不展示（cn-#130）", () => {
    const cny = (amount: string) => ({ amount, currency: "CNY" });
    expect(hasStrikePrice(cny("100.00"), cny("99.00"))).toBe(true);
    expect(hasStrikePrice(cny("99"), cny("99.00"))).toBe(false);
    expect(hasStrikePrice(cny("9.90"), cny("10.00"))).toBe(false);
    expect(hasStrikePrice(cny("0.00"), cny("10.00"))).toBe(false);
    expect(hasStrikePrice(undefined, cny("10.00"))).toBe(false);
  });
});

describe("导购查询参数", () => {
  it("解析并清洗页面参数", () => {
    const c = parseCriteria({
      q: "  steel mug ",
      brand: ["7", "x"],
      attr: ["501:2", "bad", "502:9"],
      tag: [],
      minPrice: "10",
      maxPrice: "abc",
      inStock: "true",
      sort: "PRICE_ASC",
      page: "3",
    });
    expect(c).toEqual({
      q: "steel mug",
      brand: ["7"],
      attr: ["501:2", "502:9"],
      tag: [],
      minPrice: "10",
      maxPrice: undefined,
      inStock: true,
      sort: "PRICE_ASC",
      page: 3,
    });
    expect(parseCriteria({ sort: "BOGUS", page: "-1" })).toMatchObject({ sort: undefined, page: 1, inStock: false });
    expect(parseCriteria({ page: "9999" }).page).toBe(MAX_PAGE);
    expect(parseCriteria({ q: "" }).q).toBeUndefined();
  });

  it("价格 min > max 自动交换（UAT E13）", () => {
    expect(parseCriteria({ minPrice: "50", maxPrice: "10" })).toMatchObject({ minPrice: "10", maxPrice: "50" });
    expect(parseCriteria({ minPrice: "9.5", maxPrice: "10" })).toMatchObject({ minPrice: "9.5", maxPrice: "10" });
    expect(parseCriteria({ minPrice: "50" })).toMatchObject({ minPrice: "50", maxPrice: undefined });
  });

  it("生成页面与后端查询串", () => {
    const c = parseCriteria({ q: "mug", brand: "7", attr: "501:2", inStock: "true", page: "2" });
    expect(toQuery(c).toString()).toBe("q=mug&brand=7&attr=501%3A2&inStock=true&page=2");
    expect(toQuery(c, { page: 1 }).has("page")).toBe(false);
    const api = toApiQuery(parseCriteria({ minPrice: "1", maxPrice: "9.99", sort: "NEWEST" }), "101");
    expect(api.get("categoryId")).toBe("101");
    expect(api.get("page")).toBe("1");
    expect(api.get("size")).toBe("24");
    expect(api.get("sort")).toBe("NEWEST");
    expect(hasRefinements(parseCriteria({}))).toBe(false);
    expect(hasRefinements(parseCriteria({ page: "2" }))).toBe(false);
    expect(hasRefinements(parseCriteria({ sort: "NEWEST" }))).toBe(true);
  });

  it("商品与类目地址", () => {
    expect(productHref({ slug: "steel-mug", familyId: "9", productId: "91" })).toBe("/p/steel-mug-9?v=91");
    expect(productHref({ familyId: "9", productId: "91" })).toBe("/p/item-9?v=91");
    expect(categoryHref({ slug: "kitchen", id: "1" })).toBe("/c/kitchen-1");
    expect(categoryIdFromSlug("home-kitchen-12")).toBe("12");
    expect(categoryIdFromSlug("12")).toBe("12");
    expect(categoryIdFromSlug("kitchen")).toBeUndefined();
  });

  it("在类目树中找面包屑路径", () => {
    const tree = [{ id: "1", name: "Kitchen", children: [{ id: "11", name: "Drinkware", children: [] }] }, { id: "2", name: "Home" }];
    expect(findCategoryPath(tree, "11")?.map((n) => n.name)).toEqual(["Kitchen", "Drinkware"]);
    expect(findCategoryPath(tree, "2")?.map((n) => n.name)).toEqual(["Home"]);
    expect(findCategoryPath(tree, "404")).toBeUndefined();
  });
});

describe("catalogApi", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("服务端请求公开接口：不带 Cookie，首页与类目缓存 60 秒，搜索不缓存", async () => {
    const fetch = vi.fn(async () => new Response("{}", { status: 200, headers: { "content-type": "application/json" } }));
    vi.stubGlobal("fetch", fetch);
    await catalogApi.home();
    await catalogApi.categories();
    await catalogApi.search(new URLSearchParams({ q: "mug" }));
    const calls = fetch.mock.calls as unknown as [string, RequestInit & { next?: { revalidate: number } }][];
    expect(calls[0][0]).toBe("http://localhost:8080/api/buyer/v1/catalog/home");
    expect(calls[0][1].credentials).toBe("omit");
    expect(calls[0][1].next).toEqual({ revalidate: 60 });
    expect(calls[1][0]).toContain("/catalog/categories");
    expect(calls[2][0]).toBe("http://localhost:8080/api/buyer/v1/catalog/search?q=mug");
    expect(calls[2][1].cache).toBe("no-store");
  });
});
