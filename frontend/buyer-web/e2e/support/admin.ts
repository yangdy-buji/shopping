import { createHmac, randomUUID } from "node:crypto";
import { expect, request, type APIRequestContext } from "@playwright/test";

/**
 * 详情页 E2E 的真实后端（不用替身）：E2E_BACKEND_URL 指向后端 web（直连 8080 端口，不经网关），buyer-web 的
 * API_INTERNAL_URL 指向同一后端。CI 的前端作业没有后端，未设置时这些用例跳过（冒烟与无障碍照常运行）。
 * 员工账号：E2E_ADMIN_EMAIL / E2E_ADMIN_PASSWORD，首次登录在 global-setup 中绑定 TOTP 并保存会话（TOTP 只能绑定一次）。
 */
export const BACKEND = process.env.E2E_BACKEND_URL;
/**
 * 买家接口地址：直连后端时与 BACKEND 相同；经网关运行（dev / staging）时管理后台端口不转发 /api/buyer，
 * 需设 E2E_BUYER_API_URL 为买家站地址（如 http://localhost:8000）。
 */
export const BUYER_API = process.env.E2E_BUYER_API_URL ?? BACKEND;
/** 测试商品主图：缺省用买家站自带、各环境都能打开的图；E2E_PRODUCT_IMAGE 可换成已上传的图。 */
export const PRODUCT_IMAGE =
  process.env.E2E_PRODUCT_IMAGE ?? `${process.env.E2E_BASE_URL ?? "http://localhost:3000"}/brand/home.webp`;
export const ADMIN_STATE = ".e2e-auth/admin-state.json";

/** RFC 6238（HMAC-SHA1、30 秒、6 位），与后端 Totp 一致。 */
export function totp(base32Secret: string, at = Date.now()): string {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const c of base32Secret.replace(/=+$/, "").toUpperCase()) {
    bits += alphabet.indexOf(c).toString(2).padStart(5, "0");
  }
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(at / 1000 / 30)));
  const h = createHmac("sha1", key).update(counter).digest();
  const o = h[h.length - 1] & 0x0f;
  const bin = ((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3];
  return String(bin % 1_000_000).padStart(6, "0");
}

export async function adminContext(): Promise<APIRequestContext> {
  return request.newContext({ baseURL: BACKEND, storageState: ADMIN_STATE });
}

async function xsrf(api: APIRequestContext) {
  const state = await api.storageState();
  return state.cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "";
}

export async function call(api: APIRequestContext, method: "GET" | "POST" | "PUT", path: string, data?: unknown) {
  const res = await api.fetch(path, {
    method,
    data,
    headers: method === "GET" ? {} : { "X-XSRF-TOKEN": await xsrf(api) },
  });
  expect(res.ok(), `${method} ${path} → ${res.status()} ${await res.text()}`).toBeTruthy();
  const text = await res.text();
  return text ? JSON.parse(text) : null;
}

export function priceChange(offerId: string, amount: string) {
  return {
    requestId: randomUUID(),
    reason: "e2e",
    items: [{ offerId, type: "REGULAR", amount: { amount, currency: "USD" } }],
  };
}

export interface SeededProduct {
  familyId: string;
  blackId: string;
  whiteId: string;
  offerId: string;
  canonicalPath: string;
  title: string;
}

/**
 * 后台建一个两变体（Black 上架、White 无 offer）的款：类目、品牌、款、产品 → offer → 内容审核 → 设价 199.00 → 入库 → 自动上架。
 * 名称带随机后缀，desktop 与 mobile 两个项目并行时各用各的数据。
 */
export async function seedProduct(api: APIRequestContext): Promise<SeededProduct> {
  const tag = randomUUID().slice(0, 8);
  const color = (
    await call(api, "POST", "/api/admin/v1/catalog/attributes", {
      code: `e2e_color_${tag}`,
      name: "Color",
      type: "VARIANT",
      inputType: "SINGLE",
      values: ["Black", "White"],
    })
  ).id as string;
  const attrs = (await call(api, "GET", "/api/admin/v1/catalog/attributes")) as Array<{
    code: string;
    values: Array<{ valueId: string }>;
  }>;
  const values = attrs.find((a) => a.code === `e2e_color_${tag}`)!.values;
  const root = (await call(api, "POST", "/api/admin/v1/catalog/categories", { name: `E2E Fans ${tag}` })).id;
  const leaf = (
    await call(api, "POST", "/api/admin/v1/catalog/categories", {
      parentId: root,
      name: "Tower Fans",
      taxCode: "txcd_99999999",
    })
  ).id;
  const brand = (await call(api, "POST", "/api/admin/v1/catalog/brands", { name: `Breezy ${tag}` })).id;
  const familyId = (
    await call(api, "POST", "/api/admin/v1/product-library/families", {
      categoryId: leaf,
      brandId: brand,
      name: "Tower Fan",
      variantAttrIds: [color],
    })
  ).id as string;
  const product = async (name: string, valueId: string) =>
    (
      await call(api, "POST", "/api/admin/v1/product-library/products", {
        requestId: `e2e-${tag}-${name}`,
        familyId,
        type: "GOODS",
        modelNumber: `E2E-${tag}-${name}`,
        title: `Breezy Tower Fan ${name} ${tag}`,
        variantAttrs: [{ attrId: color, valueId }],
        attrs: [],
        weightLb: 12,
        mainImage: PRODUCT_IMAGE,
        detailHtml: "<p>Whisper-quiet <strong>tower fan</strong></p><script>alert(1)</script>",
        bulletPoints: ["Whisper-quiet", "Oscillating"],
      })
    ).productId as string;
  const blackId = await product("Black", values[0].valueId);
  const whiteId = await product("White", values[1].valueId);
  const offerId = (
    await call(api, "POST", "/api/admin/v1/offers", {
      sellerSku: `E2E-${tag}`,
      productId: blackId,
      fulfillmentType: "PHYSICAL",
      returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false, policyVersion: "v1" },
      publishIntent: true,
    })
  ).offerId as string;

  let warehouseId: string | undefined;
  await expect
    .poll(async () => {
      const rows = (await call(api, "GET", `/api/admin/v1/inventory/stocks?keyword=${offerId}`)).items as Array<{
        offerId: string;
        warehouseId: string;
      }>;
      warehouseId = rows.find((r) => r.offerId === offerId)?.warehouseId;
      return warehouseId;
    })
    .toBeTruthy();
  await call(api, "POST", `/api/admin/v1/product-reviews/offers/${offerId}/content-review`, { approve: true });
  await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(offerId, "199.00"));
  const no = (
    await call(api, "POST", "/api/admin/v1/inventory/adjustments", {
      requestId: randomUUID(),
      warehouseId,
      type: "INBOUND",
      supplierName: "E2E Supplier",
      lines: [{ offerId, quantity: "5", unitCost: "90.00" }],
    })
  ).adjustmentNo;
  await call(api, "POST", `/api/admin/v1/inventory/adjustments/${no}/confirm`);
  await expect
    .poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${offerId}`)).status, { timeout: 15_000 })
    .toBe("ON_SHELF");

  const buyer = await request.newContext({ baseURL: BUYER_API });
  const buyerView = await (await buyer.get(`/api/buyer/v1/product-families/${familyId}`)).json();
  await buyer.dispose();
  return {
    familyId,
    blackId,
    whiteId,
    offerId,
    canonicalPath: buyerView.canonicalUrl,
    title: `Breezy Tower Fan Black ${tag}`,
  };
}
