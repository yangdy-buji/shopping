import type { ProductOffer, ProductPage } from "./product";

/** 测试数据：两维度（Color × Size）三个变体，当前 Black / Large；id 超出 JavaScript 安全整数。 */
export function offerFixture(overrides: Partial<ProductOffer> = {}): ProductOffer {
  return {
    offerId: "9007199254740997",
    sellerId: "1",
    shopId: "1",
    shopName: "Yuanyuan Store",
    condition: "NEW",
    fulfillmentType: "PHYSICAL",
    handlingDays: 1,
    returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false },
    warranty: { name: "1-year limited warranty", durationDays: 365, coverage: "Parts" },
    priceHidden: false,
    price: {
      unitPrice: { amount: "179.00", currency: "USD" },
      regularPrice: { amount: "199.00", currency: "USD" },
      source: "SALE",
      strikePrice: { amount: "229.99", currency: "USD" },
      strikeType: "MSRP",
      saleEndsAt: "2026-11-20T08:00:00Z",
      priceVersion: "3",
    },
    inStock: true,
    purchasable: true,
    ...overrides,
  };
}

export function pageFixture(overrides: Partial<ProductPage> = {}): ProductPage {
  const canonical = "/p/coolio-breeze-9007199254740993";
  const attr = (attrId: string, valueId: string, value: string) => ({ attrId, valueId, value });
  return {
    productId: "9007199254740995",
    familyId: "9007199254740993",
    title: "Coolio Breeze Fan Black Large",
    slug: "black-large",
    familySlug: "coolio-breeze",
    canonicalUrl: canonical,
    url: `${canonical}?v=9007199254740995`,
    status: "ACTIVE",
    availability: "IN_STOCK",
    brandName: "Coolio",
    gtin: "00012345678905",
    modelNumber: "CB-100",
    productType: "GOODS",
    mainImage: "https://img.example/main.jpg",
    media: [
      { mediaType: "IMAGE", url: "https://img.example/main.jpg", altText: "Front" },
      { mediaType: "IMAGE", url: "https://img.example/side.jpg", altText: "Side view" },
    ],
    attrs: [
      { code: "cooling_btu", name: "Cooling capacity", unit: "BTU", values: [], number: "8000" },
      { code: "color", name: "Color", values: ["Black"] },
    ],
    bulletPoints: ["Quiet </script><b>", "Remote control"],
    inTheBox: ["Fan", "Remote"],
    detailHtml: "<p>Sanitized <strong>description</strong></p>",
    prop65: { warningType: "CANCER", chemicals: ["Lead"] },
    variantDimensions: [
      { attrId: "1", name: "Color" },
      { attrId: "2", name: "Size" },
    ],
    variantAttrs: [attr("1", "11", "Black"), attr("2", "21", "Large")],
    siblings: [
      {
        productId: "9007199254740995",
        title: "Black Large",
        variantAttrs: [attr("1", "11", "Black"), attr("2", "21", "Large")],
        url: `${canonical}?v=9007199254740995`,
        status: "ACTIVE",
        onSale: true,
        sellable: true,
      },
      {
        productId: "9007199254740996",
        title: "White Large",
        variantAttrs: [attr("1", "12", "White"), attr("2", "21", "Large")],
        url: `${canonical}?v=9007199254740996`,
        status: "ACTIVE",
        onSale: false,
        sellable: false,
      },
      {
        productId: "9007199254740998",
        title: "Black Small",
        variantAttrs: [attr("1", "11", "Black"), attr("2", "22", "Small")],
        url: `${canonical}?v=9007199254740998`,
        status: "ACTIVE",
        onSale: true,
        sellable: true,
      },
    ],
    offers: [offerFixture()],
    ...overrides,
  };
}
