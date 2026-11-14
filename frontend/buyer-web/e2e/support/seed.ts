import { randomUUID } from "node:crypto";
import { expect, type APIRequestContext } from "@playwright/test";
import { call, priceChange } from "./admin";

export interface SeededShop {
  tag: string;
  title: string;
  offerId: string;
  productId: string;
  familyId: string;
  warehouseId: string;
  templateId: string;
  promotionId: string;
  serviceOfferId: string;
  serviceTitle: string;
  /** 本次建的服务方：收尾时停用，否则它（ACTIVE）会一直参与 dev 的时段合并（变更 iteration-5 #769）。 */
  providerId: string;
  outOfStock: { offerId: string; productId: string; familyId: string; title: string };
}

/**
 * 走查用的完整店铺数据（名称带随机后缀，范围只含本次商品）：自建仓库、实物 $199（满 150 减 10、满 300 减 30、$5 可领券、每人限购 3）、
 * 送装一体服务（服务方、区域 802、未来 8 天产能、到仓提货能力，同 scripts/demo/iteration-6/install.py）、一个缺货商品。
 */
export async function seedShop(api: APIRequestContext): Promise<SeededShop> {
  const tag = randomUUID().slice(0, 8).toUpperCase();
  const warehouseId = (
    await call(api, "POST", "/api/admin/v1/inventory/warehouses", {
      code: `WK${tag}`,
      name: `Walk ${tag}`,
      type: "SELF_OPERATED",
      operatorType: "PLATFORM",
      line1: "1 Main St",
      city: "Edison",
      state: "NJ",
      postalCode: "08817",
      timezone: "America/New_York",
      cutoffTime: "14:00",
      handlingDays: 1,
      capabilities: [],
      priority: 100,
    })
  ).warehouseId as string;
  const root = (await call(api, "POST", "/api/admin/v1/catalog/categories", { name: `Walk Home ${tag}` })).id;
  const leaf = (await call(api, "POST", "/api/admin/v1/catalog/categories", { parentId: root, name: `Walk Kitchen ${tag}`, taxCode: "txcd_99999999" })).id;
  const svcLeaf = (await call(api, "POST", "/api/admin/v1/catalog/categories", { parentId: root, name: `Walk Install ${tag}`, taxCode: "txcd_20030000" })).id;
  const brand = (await call(api, "POST", "/api/admin/v1/catalog/brands", { name: `Walkbrand ${tag}` })).id;

  const goods = async (sku: string, title: string, price: string, qty: number) => {
    const familyId = (await call(api, "POST", "/api/admin/v1/product-library/families", { categoryId: leaf, brandId: brand, name: title, variantAttrIds: [] })).id as string;
    const productId = (
      await call(api, "POST", "/api/admin/v1/product-library/products", {
        requestId: `walk-${tag}-${sku}`,
        familyId,
        type: "GOODS",
        modelNumber: `WALK-${tag}-${sku}`,
        title,
        variantAttrs: [],
        attrs: [],
        weightLb: 3,
        mainImage: "https://img.example.invalid/walk.png",
      })
    ).productId as string;
    const offerId = (
      await call(api, "POST", "/api/admin/v1/offers", {
        sellerSku: `WALK-${tag}-${sku}`,
        productId,
        fulfillmentType: "PHYSICAL",
        returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false, policyVersion: "v1" },
        publishIntent: true,
      })
    ).offerId as string;
    await expect
      .poll(async () => (await call(api, "GET", `/api/admin/v1/inventory/stocks?keyword=${offerId}`)).items.some((r: { offerId: string }) => r.offerId === offerId), { timeout: 30_000 })
      .toBe(true);
    await call(api, "POST", `/api/admin/v1/product-reviews/offers/${offerId}/content-review`, { approve: true });
    await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(offerId, price));
    if (qty > 0) await inbound(api, warehouseId, offerId, qty);
    return { offerId, productId, familyId, title };
  };

  const main = await goods("MAIN", `Walk Kettle ${tag}`, "199.00", 30);
  await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${main.offerId}`)).status, { timeout: 30_000 }).toBe("ON_SHELF");
  // 缺货商品：先入库上架，再盘空（到货通知只对 inStock = false 的在售商品开放）
  const out = await goods("OOS", `Walk Sold Out ${tag}`, "25.00", 1);
  await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${out.offerId}`)).status, { timeout: 30_000 }).toBe("ON_SHELF");
  await call(api, "POST", "/api/admin/v1/inventory/adjustments", {
    requestId: randomUUID(),
    warehouseId,
    type: "STOCKTAKE",
    lines: [{ offerId: out.offerId, quantity: "0" }],
  }).then(async (r) => call(api, "POST", `/api/admin/v1/inventory/adjustments/${r.adjustmentNo}/confirm`));

  const scope = { offerIds: [main.offerId] };
  const promo = (
    await call(api, "POST", "/api/admin/v1/promotion/promotions", {
      type: "ORDER_THRESHOLD",
      name: `Walk spend ${tag}`,
      scope,
      tiers: [
        { threshold: { amount: "150.00", currency: "USD" }, discount: { amount: "10.00", currency: "USD" } },
        { threshold: { amount: "300.00", currency: "USD" }, discount: { amount: "30.00", currency: "USD" } },
      ],
      startAt: new Date(Date.now() - 60_000).toISOString().replace(/\.\d+Z$/, "Z"),
      budget: { amount: "5000.00", currency: "USD" },
    })
  ).id;
  await call(api, "POST", `/api/admin/v1/promotion/promotions/${promo}/status`, { status: "ACTIVE" });
  const templateId = (
    await call(api, "POST", "/api/admin/v1/promotion/templates", {
      name: `Walk $5 off ${tag}`,
      type: "AMOUNT_OFF",
      faceValue: { amount: "5.00", currency: "USD" },
      scope,
      validityType: "RELATIVE",
      validDays: 30,
      distribution: "CLAIM",
      perUserLimit: 1,
      budget: { amount: "500.00", currency: "USD" },
    })
  ).id as string;
  await call(api, "POST", `/api/admin/v1/promotion/templates/${templateId}/status`, { status: "ACTIVE" });
  await call(api, "POST", "/api/admin/v1/purchase-limits", { scope: "OFFER", scopeId: main.offerId, perOrderMax: "3", perBuyerMax: "3", window: "LIFETIME", dimensions: ["ACCOUNT"] });

  const service = await seedInstallService(api, tag, warehouseId, String(svcLeaf), String(brand), main.offerId);
  return {
    tag,
    title: main.title,
    offerId: main.offerId,
    productId: main.productId,
    familyId: main.familyId,
    warehouseId,
    templateId,
    promotionId: String(promo),
    serviceOfferId: service.offerId,
    serviceTitle: service.title,
    providerId: service.providerId,
    outOfStock: out,
  };
}

/**
 * 走查收尾（UAT E15 测试卫生，同 scripts/demo/e2e/reverse_flows.py）：结束本次满减活动与券模板、下架本次商品，
 * 否则 “Walk spend …” 活动一直 ACTIVE，混进 dev 的真实购物车；停用本次服务方（#769，见 {@link retireServiceProvider}）。
 * 尽力而为：单项失败只记日志，不让收尾掩盖用例结果。
 */
export async function teardownShop(api: APIRequestContext, shop: SeededShop | undefined) {
  if (!shop) return;
  const steps: [string, () => Promise<unknown>][] = [
    ["promotion", () => call(api, "POST", `/api/admin/v1/promotion/promotions/${shop.promotionId}/status`, { status: "ENDED" })],
    ["template", () => call(api, "POST", `/api/admin/v1/promotion/templates/${shop.templateId}/status`, { status: "ENDED" })],
    [
      "offers",
      () => call(api, "POST", "/api/admin/v1/offers/off-shelf", { offerIds: [shop.offerId, shop.outOfStock.offerId, shop.serviceOfferId] }),
    ],
    ["provider", () => retireServiceProvider(api, shop.providerId)],
  ];
  for (const [what, run] of steps) {
    try {
      await run();
    } catch (e) {
      console.warn(`teardownShop ${shop.tag} ${what}: ${String(e).slice(0, 200)}`);
    }
  }
}

async function inbound(api: APIRequestContext, warehouseId: string, offerId: string, qty: number) {
  const no = (
    await call(api, "POST", "/api/admin/v1/inventory/adjustments", {
      requestId: randomUUID(),
      warehouseId,
      type: "INBOUND",
      supplierName: "Walk Supplier",
      lines: [{ offerId, quantity: String(qty), unitCost: "50.00" }],
    })
  ).adjustmentNo;
  await call(api, "POST", `/api/admin/v1/inventory/adjustments/${no}/confirm`);
}

/** 未完成的工单状态：停用会把已预约 / 已派单的转人工改派，所以名下还有这些工单时不停用（与 scripts/ops/cleanup-e2e-leftovers.py 同一规则）。 */
const OPEN_WORK_ORDER = ["PENDING_SCHEDULE", "SCHEDULED", "DISPATCHED", "IN_PROGRESS"];

/**
 * 停用测试服务方（变更 iteration-5 #769）：dev 上历次走查留下的 ACTIVE 服务方会按“日期 + 窗口”合并遮住后来的服务方（5-#600）。
 * 名下还有未完成工单时保留（返回 false），由清理脚本日后人工核对。
 */
export async function retireServiceProvider(api: APIRequestContext, providerId: string | undefined): Promise<boolean> {
  if (!providerId) return false;
  for (const status of OPEN_WORK_ORDER) {
    const page = await call(api, "GET", `/api/admin/v1/service/work-orders?providerId=${providerId}&status=${status}&page=1&size=1`);
    if (Number(page?.total ?? 0) > 0) return false;
  }
  await call(api, "POST", `/api/admin/v1/service/providers/${providerId}/suspend`, { reason: "e2e teardown" });
  return true;
}

/** 启用状态的服务方：两份资质过审、服务区域、未来 8 天产能（可单独用，如改派目标）。 */
export async function seedServiceProvider(api: APIRequestContext, tag: string, zipPrefix: string) {
  const day = (n: number) => new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10);
  const name = `Walk Install Team ${tag}`;
  const provider = (
    await call(api, "POST", "/api/admin/v1/service/providers", {
      providerCode: `WALK-${tag}`,
      providerType: "SELF",
      name,
      contactPhone: "+12015550100",
      contactEmail: "team@example.test",
      integrationMode: "MANUAL",
    })
  ).id as string;
  for (const t of ["GENERAL_LIABILITY", "WORKERS_COMP"]) {
    const lid = (
      await call(api, "POST", `/api/admin/v1/service/providers/${provider}/licenses`, {
        licenseType: t,
        licenseNo: `${t}-${tag}`,
        validFrom: day(-1),
        validTo: day(365),
      })
    ).id;
    await call(api, "POST", `/api/admin/v1/service/licenses/${lid}/review`, { approved: true });
  }
  await call(api, "POST", `/api/admin/v1/service/providers/${provider}/resume`, {});
  await call(api, "PUT", `/api/admin/v1/service/providers/${provider}/areas`, [
    { zipPrefix, serviceType: "DELIVERY_INSTALL", timeZone: "America/Denver", leadDays: 0 },
  ]);
  await call(api, "PUT", `/api/admin/v1/service/providers/${provider}/capacity`, {
    from: day(3),
    to: day(10),
    windows: [{ windowCode: "AM", start: "08:00", end: "12:00", capacity: 5 }],
  });
  return { id: provider, name };
}

async function seedInstallService(api: APIRequestContext, tag: string, warehouseId: string, leaf: string, brand: string, mainOffer: string) {
  const provider = (await seedServiceProvider(api, tag, "802")).id;
  await call(api, "PUT", `/api/admin/v1/inventory/warehouses/${warehouseId}/service-capabilities`, {
    capabilities: [{ serviceType: "DELIVERY_INSTALL", providerId: provider, zipPrefixes: ["802"], enabled: true }],
  });
  const title = `Walk Delivery Install ${tag}`;
  const familyId = (await call(api, "POST", "/api/admin/v1/product-library/families", { categoryId: leaf, brandId: brand, name: title, variantAttrIds: [] })).id;
  const productId = (
    await call(api, "POST", "/api/admin/v1/product-library/products", {
      requestId: `walk-${tag}-svc`,
      familyId,
      type: "SERVICE",
      modelNumber: `WALK-${tag}-SVC`,
      title,
      variantAttrs: [],
      attrs: [],
      mainImage: "https://example.test/service.jpg",
      serviceSpec: { kind: "DELIVERY_INSTALL", requiresAppointment: true, sameVisitAsDelivery: true, includes: ["Mounting"], excludes: ["Electrical work"] },
    })
  ).productId;
  const offerId = (
    await call(api, "POST", "/api/admin/v1/offers", {
      sellerSku: `WALK-${tag}-SVC`,
      productId,
      fulfillmentType: "SERVICE_APPOINTMENT",
      returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, policyVersion: "v1" },
      publishIntent: true,
    })
  ).offerId as string;
  await call(api, "POST", `/api/admin/v1/product-reviews/offers/${offerId}/content-review`, { approve: true });
  await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(offerId, "120.00"));
  await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${offerId}`)).status, { timeout: 30_000 }).toBe("ON_SHELF");
  await call(api, "PUT", `/api/admin/v1/offers/${mainOffer}/services`, [
    { serviceOfferId: offerId, mode: "OPTIONAL", exclusiveGroup: "INSTALL", requiresOnSite: false, sortOrder: 1 },
  ]);
  return { offerId, title, providerId: provider };
}
