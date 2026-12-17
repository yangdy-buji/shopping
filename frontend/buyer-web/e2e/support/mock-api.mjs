// 冒烟 E2E / Lighthouse CI 用的最小后端桩（Node 标准库，无依赖）：只在没有真实后端时由 playwright.config / lighthouserc 启动，
// buyer-web 服务端经 API_INTERNAL_URL 指向这里。提供买家站运行时设置（法律页面开关打开、测试用 GA4 衡量 ID）、
// 类目树、类目 / 搜索列表、一个商品详情与图片，其余接口 404（页面按接口不可用降级）。
// 浏览器侧的 /api/buyer/* 仍打到 buyer-web 自身（同域、无代理），返回 404 —— 会话按游客处理。
import { createServer } from "node:http";

const PORT = Number(process.env.MOCK_API_PORT ?? 3999);
const ORIGIN = `http://localhost:${PORT}`;
const LEGAL = process.env.MOCK_LEGAL_PAGES !== "false";
const GA4 = process.env.MOCK_GA4_ID ?? "G-E2ETEST01";

const FAMILY = "9007199254740993";
const PRODUCT = "9007199254740995";
const CANONICAL = `/p/coolio-breeze-${FAMILY}`;

const card = (i) => ({
  productId: String(9007199254741000 + i),
  familyId: FAMILY,
  slug: "coolio-breeze",
  lowestOfferId: String(9007199254742000 + i),
  title: `Coolio Breeze Fan ${i + 1}`,
  mainImage: `${ORIGIN}/img/${i}.svg`,
  brandName: "Coolio",
  minPrice: { amount: `${49 + i}.00`, currency: "USD" },
  priceHidden: false,
  offerCount: 1,
  variantCount: 1,
  inStock: true,
  hasInstallService: false,
  fulfillmentTypes: ["PHYSICAL"],
  tags: [],
});

const productPage = {
  productId: PRODUCT,
  familyId: FAMILY,
  title: "Coolio Breeze Fan Black Large",
  slug: "black-large",
  familySlug: "coolio-breeze",
  canonicalUrl: CANONICAL,
  url: CANONICAL,
  status: "ACTIVE",
  availability: "IN_STOCK",
  brandName: "Coolio",
  productType: "GOODS",
  mainImage: `${ORIGIN}/img/main.svg`,
  media: [{ mediaType: "IMAGE", url: `${ORIGIN}/img/main.svg`, altText: "Coolio Breeze fan, front view" }],
  attrs: [{ code: "color", name: "Color", values: ["Black"] }],
  bulletPoints: ["Quiet operation", "Remote control included"],
  inTheBox: ["Fan", "Remote"],
  detailHtml: "<p>A quiet fan for any room.</p>",
  variantDimensions: [],
  variantAttrs: [],
  siblings: [],
  offers: [
    {
      offerId: "9007199254740997",
      sellerId: "1",
      shopId: "1",
      shopName: "VS Goods",
      condition: "NEW",
      fulfillmentType: "PHYSICAL",
      handlingDays: 2,
      returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: true },
      priceHidden: false,
      price: { unitPrice: { amount: "179.00", currency: "USD" }, regularPrice: { amount: "179.00", currency: "USD" }, source: "REGULAR", priceVersion: "1" },
      inStock: true,
      purchasable: true,
    },
  ],
  similar: [],
};

function svg(label) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="600" height="600" viewBox="0 0 600 600"><rect width="600" height="600" fill="#e8eef8"/><text x="300" y="310" font-size="40" text-anchor="middle" fill="#184c99">${label}</text></svg>`;
}

function send(res, status, body, type = "application/json") {
  res.writeHead(status, { "content-type": type, "cache-control": "no-store" });
  res.end(type === "application/json" ? JSON.stringify(body) : body);
}

createServer((req, res) => {
  const url = new URL(req.url ?? "/", ORIGIN);
  const p = url.pathname;
  if (p === "/health") return send(res, 200, { ok: true });
  if (p.startsWith("/img/")) return send(res, 200, svg(p.slice(5).replace(".svg", "")), "image/svg+xml");
  if (p === "/api/buyer/v1/site/settings") return send(res, 200, {
      legalPages: LEGAL,
      ga4MeasurementId: GA4,
      legalEntityName: "VoyageSeek LLC",
      legalContactEmail: "support@voyageseekllc.com",
      legalAddress: null,
    });
  if (p === "/api/buyer/v1/catalog/home") return send(res, 200, { floors: [] });
  if (p === "/api/buyer/v1/catalog/categories") {
    return send(res, 200, [{ id: "1", name: "Kitchen", slug: "kitchen", children: [] }]);
  }
  if (p === "/api/buyer/v1/catalog/search") {
    const items = Array.from({ length: 6 }, (_, i) => card(i));
    return send(res, 200, { total: items.length, page: 1, size: 24, items, facets: [] });
  }
  if (p === `/api/buyer/v1/product-families/${FAMILY}/route`) {
    return send(res, 200, { familyId: FAMILY, familySlug: "coolio-breeze", productId: PRODUCT, status: "ACTIVE", requestedMatched: true, canonicalUrl: CANONICAL, url: CANONICAL });
  }
  if (p === `/api/buyer/v1/product-families/${FAMILY}`) return send(res, 200, productPage);
  // link-in-bio（平台 SPI G4）：vsmall 有两个条目（追踪短链），其他账号名为空
  if (p === "/api/buyer/v1/growth/bio" || p === "/api/buyer/v1/growth/bio/vsmall") {
    return send(res, 200, {
      handle: p.endsWith("/vsmall") ? "vsmall" : null,
      displayName: p.endsWith("/vsmall") ? "VSmall" : null,
      entries: [
        { entryId: "91", title: "Bladeless Neck Fan", url: "https://go.example.test/Ab3dE9", imageUrl: `${ORIGIN}/img/fan.svg`, endsAt: "2099-01-01T00:00:00Z" },
        { entryId: "92", title: "Shop all fans", url: "https://go.example.test/Zz9yX1" },
      ],
    });
  }
  if (p.startsWith("/api/buyer/v1/growth/bio/")) return send(res, 200, { handle: p.split("/").pop(), displayName: null, entries: [] });
  return send(res, 404, { code: "COMMON_NOT_FOUND", message: "Not found" });
}).listen(PORT, () => {
  console.log(`mock buyer API on ${ORIGIN}`);
});
