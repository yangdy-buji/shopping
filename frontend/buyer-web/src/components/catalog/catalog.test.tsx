import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CART_CHANGED_EVENT } from "@/lib/trade";
import { hasRefinements, parseCriteria, quickAddMode, toApiQuery, type ItemCard, type SearchResponse } from "@/lib/catalog";
import { HomeFloors } from "./home-floors";
import { ProductCard } from "./product-card";
import { SearchBox } from "./search-box";
import { SearchResults } from "./search-results";

const usd = (amount: string) => ({ amount, currency: "USD" });

export const mug: ItemCard = {
  productId: "91",
  familyId: "9",
  slug: "steel-mug",
  title: "Steel Mug",
  brandName: "Acme",
  mainImage: "https://img.example.test/91.jpg",
  minPrice: usd("12.00"),
  minStrikePrice: usd("20.00"),
  priceHidden: false,
  offerCount: 1,
  variantCount: 3,
  inStock: true,
  tags: ["Free shipping"],
};

describe("商品卡", () => {
  afterEach(cleanup);

  it("显示价格、划线价、规格数与活动标签，链接到款式详情", () => {
    render(<ProductCard item={mug} />);
    expect(screen.getByRole("link").getAttribute("href")).toBe("/p/steel-mug-9?v=91");
    expect(screen.getByText("$12.00")).toBeTruthy();
    expect(screen.getByText("$20.00").tagName).toBe("S");
    expect(screen.getByText("List price:")).toBeTruthy();
    expect(screen.getByText("3 options")).toBeTruthy();
    expect(screen.getByRole("list", { name: "Promotions" })).toBeTruthy();
    expect(screen.getByRole("img").getAttribute("alt")).toBe("Steel Mug");
  });

  it("隐藏价格的商品不显示价格；无货与多卖家提示", () => {
    const { rerender } = render(<ProductCard item={{ ...mug, priceHidden: true, minPrice: undefined, minStrikePrice: undefined }} />);
    expect(screen.getByText("Add to cart to see price")).toBeTruthy();
    expect(screen.queryByText("$12.00")).toBeNull();
    rerender(<ProductCard item={{ ...mug, inStock: false, offerCount: 3, minStrikePrice: undefined, variantCount: 1, tags: [] }} />);
    expect(screen.getByText("Currently unavailable")).toBeTruthy();
    expect(screen.getByText(/3 sellers, from/)).toBeTruthy();
    expect(screen.queryByText("1 options")).toBeNull();
  });
});

describe("列表一键加购（#690）", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const single: ItemCard = { ...mug, variantCount: 1, lowestOfferId: "501", fulfillmentTypes: ["PHYSICAL"] };

  it("只对单规格、单卖家、有货的纯实物显示加购；多规格去详情页选；非实物与无货不显示", () => {
    expect(quickAddMode(single)).toBe("add");
    expect(quickAddMode({ ...single, variantCount: 3 })).toBe("options");
    expect(quickAddMode({ ...single, inStock: false })).toBeNull();
    expect(quickAddMode({ ...single, offerCount: 2 })).toBeNull();
    expect(quickAddMode({ ...single, fulfillmentTypes: ["VOUCHER"] })).toBeNull();
    expect(quickAddMode({ ...single, fulfillmentTypes: ["PHYSICAL", "CREDENTIAL"] })).toBeNull();
    expect(quickAddMode({ ...single, fulfillmentTypes: undefined })).toBeNull();
    expect(quickAddMode({ ...single, lowestOfferId: undefined })).toBeNull();
  });

  it("点“Add to cart”按数量 1 加购，显示已加入与购物车入口，并通知页头刷新件数", async () => {
    const fetchMock = vi.fn(async () =>
      new Response(JSON.stringify({ messages: [] }), { status: 200, headers: { "content-type": "application/json" } }),
    );
    vi.stubGlobal("fetch", fetchMock);
    const changed = vi.fn();
    window.addEventListener(CART_CHANGED_EVENT, changed);
    render(<ProductCard item={single} />);
    fireEvent.click(screen.getByRole("button", { name: "Add to cart: Steel Mug" }));
    await screen.findByRole("link", { name: "View cart" });
    expect(screen.getByTestId("card-quick-add").textContent).toBe("Added");
    // 读屏名称随可见文字变化，且以可见文字开头（WCAG 2.5.3，#767）
    expect(screen.getByTestId("card-quick-add").getAttribute("aria-label")).toBe("Added: Steel Mug");
    const call = fetchMock.mock.calls.map((c) => c as unknown[]).find((c) => String(c[0]).endsWith("/cart/items"));
    expect(JSON.parse(String((call?.[1] as RequestInit).body))).toMatchObject({ offerId: "501", quantity: "1" });
    expect(changed).toHaveBeenCalledTimes(1);
    window.removeEventListener(CART_CHANGED_EVENT, changed);
  });

  it("加购失败给出提示；多规格显示“Choose options”链接到详情页；非实物没有按钮", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () =>
        new Response(JSON.stringify({ code: "COMMON_INTERNAL", message: "boom" }), {
          status: 500,
          headers: { "content-type": "application/json" },
        }),
      ),
    );
    const { rerender } = render(<ProductCard item={single} />);
    fireEvent.click(screen.getByRole("button", { name: "Add to cart: Steel Mug" }));
    await screen.findByText("Couldn't add. Try again.");
    rerender(<ProductCard item={{ ...single, variantCount: 3 }} />);
    expect(screen.getByRole("link", { name: "Choose options for Steel Mug" }).getAttribute("href")).toBe("/p/steel-mug-9?v=91");
    expect(screen.queryByTestId("card-quick-add")).toBeNull();
    rerender(<ProductCard item={{ ...single, fulfillmentTypes: ["VOUCHER"] }} />);
    expect(screen.queryByTestId("card-quick-add")).toBeNull();
    expect(screen.queryByTestId("card-choose-options")).toBeNull();
  });
});

describe("搜索结果", () => {
  afterEach(cleanup);

  const result: SearchResponse = {
    total: 60,
    page: 2,
    size: 24,
    items: [mug],
    facets: [
      { name: "Category", key: "category", buckets: [{ value: "11", label: "Drinkware", count: 5 }] },
      { name: "Brand", key: "brand", buckets: [{ value: "7", label: "Acme", count: 5 }, { value: "8", label: "Bolt", count: 1 }] },
      { name: "Color", key: "attr:501", buckets: [{ value: "2", label: "Blue", count: 2 }] },
      { name: "Highlights", key: "tag", buckets: [{ value: "plat.final_sale", label: "Final sale", count: 1 }] },
      { name: "Odd", key: "other", buckets: [] },
    ],
    relaxedQuery: true,
    didYouMean: "steel mug",
  };

  it("筛选表单、分面、排序与分页保留条件", () => {
    const criteria = parseCriteria({ q: "stel mug", attr: "501:2", page: "2" });
    render(
      <SearchResults result={result} criteria={criteria} basePath="/search" hidden={{ category: "1" }} categoryLink={(id) => `/x/${id}`} />,
    );
    expect(screen.getByRole("heading", { name: /60 results for/ })).toBeTruthy();
    expect(screen.getByRole("note").textContent).toContain("some of your words");
    expect(screen.getByRole("link", { name: "steel mug" }).getAttribute("href")).toBe("/search?q=steel%20mug");
    expect(screen.getByRole("link", { name: /Drinkware/ }).getAttribute("href")).toBe("/x/11");
    expect((screen.getByLabelText(/Blue/) as HTMLInputElement).checked).toBe(true);
    expect((screen.getByLabelText(/Acme/) as HTMLInputElement).checked).toBe(false);
    expect(screen.queryByText("Odd")).toBeNull();
    expect((screen.getByLabelText("Sort by") as HTMLSelectElement).value).toBe("RELEVANCE");
    const pager = screen.getByRole("navigation", { name: "Pagination" });
    expect(within(pager).getByText("Page 2 of 3")).toBeTruthy();
    expect(within(pager).getByRole("link", { name: "Previous" }).getAttribute("href")).toBe("/search?q=stel+mug&attr=501%3A2&category=1");
    expect(within(pager).getByRole("link", { name: "Next" }).getAttribute("href")).toContain("page=3");
    expect(screen.getByRole("link", { name: "Clear filters" }).getAttribute("href")).toBe("/search?q=stel+mug&category=1");
  });

  it("只有一个选项的筛选组不显示，已选中的除外（cn-#84）", () => {
    const one = {
      ...result,
      facets: [
        { name: "Brand", key: "brand", buckets: [{ value: "7", label: "Acme", count: 5 }] },
        { name: "Color", key: "attr:501", buckets: [{ value: "2", label: "Blue", count: 2 }] },
      ],
    };
    render(<SearchResults result={one} criteria={parseCriteria({ q: "mug", attr: "501:2" })} basePath="/search" categoryLink={(id) => id} />);
    expect(screen.queryByLabelText(/Acme/)).toBeNull();
    expect((screen.getByLabelText(/Blue/) as HTMLInputElement).checked).toBe(true);
  });

  it("没有结果时给出下一步", () => {
    render(
      <SearchResults result={{ total: 0, items: [], facets: [] }} criteria={parseCriteria({})} basePath="/c/kitchen-1" categoryLink={(id) => id} />,
    );
    expect(screen.getByRole("heading", { name: "0 results" })).toBeTruthy();
    // 类目页没有关键词也没有筛选：说明暂无商品，不提示换关键词（验收 2026-12-17）
    expect(screen.getByText("No products here yet")).toBeTruthy();
    expect(screen.queryByText("No results found")).toBeNull();
    expect(screen.queryByRole("navigation", { name: "Pagination" })).toBeNull();
    expect(screen.getByRole("link", { name: "Clear filters" }).getAttribute("href")).toBe("/c/kitchen-1");
    cleanup();
    // 有筛选：引导清除筛选
    render(
      <SearchResults result={{ total: 0, items: [], facets: [] }} criteria={parseCriteria({ inStock: "true" })} basePath="/c/kitchen-1" categoryLink={(id) => id} />,
    );
    expect(screen.getByText("No products match these filters")).toBeTruthy();
    cleanup();
    // 有关键词：照旧提示换关键词
    render(
      <SearchResults result={{ total: 0, items: [], facets: [] }} criteria={parseCriteria({ q: "zzz" })} basePath="/search" categoryLink={(id) => id} />,
    );
    expect(screen.getByText("No results found")).toBeTruthy();
  });

  it("标签筛选：分面渲染成勾选框，已选的保持勾选，非法值丢弃（变更 iteration-5 #481）", () => {
    const criteria = parseCriteria({ tag: ["plat.final_sale", "<x>"] });
    expect(criteria.tag).toEqual(["plat.final_sale"]);
    render(<SearchResults result={result} criteria={criteria} basePath="/search" categoryLink={(id) => id} />);
    const box = screen.getByLabelText(/Final sale/) as HTMLInputElement;
    expect(box.checked).toBe(true);
    expect(box.name).toBe("tag");
    expect(box.value).toBe("plat.final_sale");
    expect(toApiQuery(criteria).getAll("tag")).toEqual(["plat.final_sale"]);
    expect(hasRefinements(criteria)).toBe(true);
  });

  it("单条结果的文案", () => {
    render(<SearchResults result={{ total: 1, items: [mug] }} criteria={parseCriteria({})} basePath="/search" categoryLink={(id) => id} />);
    expect(screen.getByRole("heading", { name: "1 result" })).toBeTruthy();
  });
});

describe("首页楼层与搜索框", () => {
  afterEach(cleanup);

  it("按顺序渲染 Banner、类目入口与商品楼层，忽略未接入的楼层", () => {
    render(
      <HomeFloors
        floors={[
          { id: "1", type: "BANNER", title: "Hero", banners: [{ image: "https://img/b.jpg", alt: "Fall sale", link: "/c/kitchen-1" }, { image: "https://img/c.jpg", alt: "No link" }] },
          { id: "2", type: "CATEGORY_ENTRY", title: "Shop by category", categories: [{ id: "11", name: "Drinkware", slug: "drinkware", image: "https://img/d.jpg" }] },
          { id: "3", type: "PRODUCT_LIST", title: "Top picks", items: [mug] },
          { id: "4", type: "PRODUCT_LIST", items: [] },
          { id: "5", type: "CATEGORY_ENTRY", categories: [] },
          { id: "6", type: "BANNER", banners: [] },
          { id: "7", type: "RECENTLY_VIEWED" },
        ]}
      />,
    );
    expect(screen.getByRole("img", { name: "Fall sale" }).closest("a")?.getAttribute("href")).toBe("/c/kitchen-1");
    expect(screen.getByRole("img", { name: "No link" }).closest("a")).toBeNull();
    expect(screen.getByRole("link", { name: "Drinkware" }).getAttribute("href")).toBe("/c/drinkware-11");
    expect(screen.getByRole("heading", { name: "Top picks" })).toBeTruthy();
    expect(screen.getByRole("list", { name: "Top picks" })).toBeTruthy();
  });

  it("搜索框是提交到 /search 的 GET 表单", () => {
    render(<SearchBox defaultValue="mug" />);
    const form = screen.getByRole("search");
    expect(form.getAttribute("action")).toBe("/search");
    expect(form.getAttribute("method")).toBe("get");
    expect((screen.getByLabelText("Search products") as HTMLInputElement).value).toBe("mug");
  });
});
