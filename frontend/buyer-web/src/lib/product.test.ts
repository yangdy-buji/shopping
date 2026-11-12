import { ApiError } from "@yuanyuan/api-client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import {
  fetchProductPage,
  fetchProductRoute,
  formatSaleEnds,
  money,
  parseProductSegment,
  primaryOffer,
  productJsonLd,
  serializeJsonLd,
  siteUrl,
  strikeLabel,
  variantGroups,
  type ProductRoute,
} from "./product";
import { offerFixture, pageFixture } from "./product.fixture";
import { decideProductRoute, isProductPath } from "./product-route";

describe("详情页 URL 段", () => {
  it("按最后一个 - 拆分，id 保持字符串", () => {
    expect(parseProductSegment("coolio-breeze-9007199254740993")).toEqual({
      familySlug: "coolio-breeze",
      familyId: "9007199254740993",
    });
    expect(parseProductSegment("caf%C3%A9-12")).toEqual({ familySlug: "café", familyId: "12" });
    expect(parseProductSegment("%E0%A4%A-12")).toEqual({ familySlug: "%E0%A4%A", familyId: "12" });
  });

  it("不合法的段返回 null", () => {
    for (const s of ["noid", "-12", "name-abc", "name-", "name-12345678901234567890"]) {
      expect(parseProductSegment(s)).toBeNull();
    }
  });
});

describe("后端调用", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("详情与路由判定都不缓存、不带 Cookie", async () => {
    const f = vi.fn().mockImplementation(async () => new Response("{}", { status: 200 }));
    vi.stubGlobal("fetch", f);
    await fetchProductPage("12", "34");
    await fetchProductRoute("12", null);
    expect(f.mock.calls[0][0]).toBe("http://localhost:8080/api/buyer/v1/product-families/12?v=34");
    expect(f.mock.calls[1][0]).toBe("http://localhost:8080/api/buyer/v1/product-families/12/route");
    for (const [, init] of f.mock.calls) {
      expect(init.cache).toBe("no-store");
      expect(init.credentials).toBe("omit");
    }
  });
});

describe("价格展示辅助", () => {
  it("划线价标注依据", () => {
    expect(strikeLabel("WAS_PRICE", testT("lib.product"))).toBe("Was");
    expect(strikeLabel("MSRP", testT("lib.product"))).toBe("MSRP");
    expect(strikeLabel("NONE", testT("lib.product"))).toBeNull();
    expect(strikeLabel(undefined, testT("lib.product"))).toBeNull();
  });

  it("限时价截止按洛杉矶时区", () => {
    expect(formatSaleEnds("2026-11-20T08:00:00Z")).toBe("Nov 20, 12:00 AM PST");
    expect(formatSaleEnds("2026-07-01T19:30:00Z")).toBe("Jul 1, 12:30 PM PDT");
  });

  it("金额格式化，空值为空串", () => {
    expect(money({ amount: "1299.5", currency: "USD" })).toBe("$1,299.50");
    expect(money({ amount: "5" })).toBe("$5.00");
    expect(money(undefined)).toBe("");
  });

  it("主 offer 优先可购买的", () => {
    const a = offerFixture({ offerId: "1", purchasable: false });
    const b = offerFixture({ offerId: "2" });
    expect(primaryOffer(pageFixture({ offers: [a, b] }))?.offerId).toBe("2");
    expect(primaryOffer(pageFixture({ offers: [a] }))?.offerId).toBe("1");
    expect(primaryOffer(pageFixture({ offers: undefined }))).toBeUndefined();
  });

  it("SITE_URL 默认本地", () => {
    expect(siteUrl()).toBe("http://localhost:3000");
  });
});

describe("变体选择", () => {
  it("每个维度列出取值；优先保持其他维度不变", () => {
    const [color, size] = variantGroups(pageFixture());
    expect(color.name).toBe("Color");
    expect(color.choices).toEqual([
      { value: "Black", href: null, selected: true, available: true, outOfStock: false },
      {
        value: "White",
        href: "/p/coolio-breeze-9007199254740993?v=9007199254740996",
        selected: false,
        available: false,
        outOfStock: false,
      },
    ]);
    expect(size.choices[1]).toEqual({
      value: "Small",
      href: "/p/coolio-breeze-9007199254740993?v=9007199254740998",
      selected: false,
      available: true,
      outOfStock: false,
    });
  });

  it("可售看点击后到达的变体：精确匹配缺货标 outOfStock；缺字段按在售处理（旧数据）", () => {
    const base = pageFixture();
    const soldOutSmall = (base.siblings ?? []).map((s) => (s.productId === "9007199254740998" ? { ...s, sellable: false } : s));
    expect(variantGroups({ ...base, siblings: soldOutSmall })[1].choices[1]).toMatchObject({ value: "Small", available: true, outOfStock: true });
    const legacy = (base.siblings ?? []).map(({ sellable: _drop, ...s }) => s);
    expect(variantGroups({ ...base, siblings: legacy })[1].choices[1]).toMatchObject({ outOfStock: false });
  });

  it("没有完全匹配时跳到含该取值的第一个变体；无维度时为空", () => {
    const page = pageFixture({
      variantAttrs: [
        { attrId: "1", valueId: "12", value: "White" },
        { attrId: "2", valueId: "21", value: "Large" },
      ],
    });
    const size = variantGroups(page)[1];
    expect(size.choices[1].href).toBe("/p/coolio-breeze-9007199254740993?v=9007199254740998");
    expect(variantGroups(pageFixture({ variantDimensions: undefined }))).toEqual([]);
  });
});

describe("结构化数据", () => {
  it("Product 字段来自产品、价格与可售", () => {
    const ld = productJsonLd(pageFixture(), "https://shop.example.com");
    expect(ld).toMatchObject({
      "@type": "Product",
      name: "Coolio Breeze Fan Black Large",
      sku: "9007199254740995",
      gtin: "00012345678905",
      mpn: "CB-100",
      brand: { "@type": "Brand", name: "Coolio" },
      image: ["https://img.example/main.jpg", "https://img.example/side.jpg"],
      offers: {
        price: "179.00",
        priceCurrency: "USD",
        priceValidUntil: "2026-11-20",
        availability: "https://schema.org/InStock",
        url: "https://shop.example.com/p/coolio-breeze-9007199254740993?v=9007199254740995",
        seller: { name: "Yuanyuan Store" },
      },
    });
  });

  it("隐藏价格不输出 price；停产与缺货的 availability", () => {
    const hidden = productJsonLd(
      pageFixture({ offers: [offerFixture({ priceHidden: true, price: undefined })] }),
      "https://s.example",
    );
    expect(hidden.offers).not.toHaveProperty("price");
    expect(hidden.offers).not.toHaveProperty("priceCurrency");

    const retired = productJsonLd(
      pageFixture({ availability: "DISCONTINUED", offers: [], gtin: undefined, brandName: undefined }),
      "https://s.example",
    );
    expect(retired.offers).toMatchObject({ availability: "https://schema.org/Discontinued" });
    expect(retired).not.toHaveProperty("gtin");
    expect(retired).not.toHaveProperty("brand");

    const unknown = productJsonLd(
      pageFixture({ availability: "SOMETHING_NEW", media: [], mainImage: undefined, bulletPoints: [], modelNumber: undefined }),
      "https://s.example",
    );
    expect(unknown.offers).toMatchObject({ availability: "https://schema.org/OutOfStock" });
    expect(unknown.image).toEqual([]);
    expect(unknown).not.toHaveProperty("description");
  });

  it("序列化转义 <，不能闭合 script", () => {
    const out = serializeJsonLd({ name: "</script><script>alert(1)</script>" });
    expect(out).not.toContain("<");
    expect(JSON.parse(out).name).toBe("</script><script>alert(1)</script>");
  });
});

describe("详情页路由判定", () => {
  const route = {
    familySlug: "coolio-breeze",
    status: "ACTIVE",
    requestedMatched: true,
    canonicalUrl: "/p/coolio-breeze-12",
  };
  const ok = (r: object) => vi.fn<(familyId: string, v: string | null) => Promise<ProductRoute>>().mockResolvedValue({ ...route, ...r });
  const decide = (path: string, qs: string, f: (familyId: string, v: string | null) => Promise<ProductRoute>) =>
    decideProductRoute(path, new URLSearchParams(qs), f);

  it("只处理 /p/{段}", async () => {
    expect(isProductPath("/p/x-1")).toBe(true);
    expect(isProductPath("/p/x-1/reviews")).toBe(false);
    expect(await decide("/p/x-1/reviews", "", ok({}))).toEqual({ type: "next" });
  });

  it("规范地址放行；不带 v 不重定向", async () => {
    expect(await decide("/p/coolio-breeze-12", "v=34", ok({}))).toEqual({ type: "next" });
    expect(await decide("/p/coolio-breeze-12", "", ok({ requestedMatched: false }))).toEqual({ type: "next" });
  });

  it("v 不属于该款 → 301 到款页（去掉 v）", async () => {
    expect(await decide("/p/coolio-breeze-12", "v=99&ref=a", ok({ requestedMatched: false }))).toEqual({
      type: "redirect",
      location: "/p/coolio-breeze-12?ref=a",
    });
  });

  it("slug 过期 → 301；封禁 → 410；不存在或段不合法 → 404", async () => {
    expect(await decide("/p/old-12", "v=34", ok({}))).toEqual({ type: "redirect", location: "/p/coolio-breeze-12?v=34" });
    expect(await decide("/p/old-12", "", ok({ canonicalUrl: undefined }))).toEqual({
      type: "redirect",
      location: "/p/old-12",
    });
    expect(await decide("/p/coolio-breeze-12", "", ok({ status: "BLOCKED" }))).toEqual({ type: "gone" });
    expect(await decide("/p/no-id", "", ok({}))).toEqual({ type: "notFound" });
    const missing = vi.fn().mockRejectedValue(new ApiError(404, { code: "PRODUCT_FAMILY_NOT_FOUND", message: "x" }));
    expect(await decide("/p/coolio-breeze-12", "", missing)).toEqual({ type: "notFound" });
  });

  it("后端故障时放行，不误判为 404 / 410", async () => {
    const down = vi.fn().mockRejectedValue(new ApiError(503, { code: "COMMON_UNAVAILABLE", message: "x" }));
    expect(await decide("/p/coolio-breeze-12", "", down)).toEqual({ type: "next" });
  });
});
