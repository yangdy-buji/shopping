import { request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type FreightTemplateItem = S["FreightTemplateItem"];
export type FreightTemplateRequest = S["FreightTemplateRequest"];
export type FreightRuleItem = S["FreightRuleItem"];

const base = "/api/admin/v1/fulfillment/freight-templates";

/** 运费模板接口（员工以自营商家视角）。 */
export const freightApi = {
  list: () => request<FreightTemplateItem[]>(base),
  create: (body: FreightTemplateRequest) => request<S["FreightTemplateSaved"]>(base, { method: "POST", body }),
  update: (id: string, body: FreightTemplateRequest) =>
    request<S["FreightTemplateSaved"]>(`${base}/${id}`, { method: "PUT", body }),
  disable: (id: string) => request<void>(`${base}/${id}/disable`, { method: "POST" }),
};

export const CHARGE_MODE_LABELS: Record<string, string> = { FIXED: "固定运费", BY_WEIGHT: "按重量（oz）", BY_QUANTITY: "按件数" };
export const DELIVERY_BY_LABELS: Record<string, string> = { PLATFORM: "平台配送", SELLER: "商家配送" };
export const SERVICE_LEVEL_LABELS: Record<string, string> = { STANDARD: "标准", EXPEDITED: "加急" };
