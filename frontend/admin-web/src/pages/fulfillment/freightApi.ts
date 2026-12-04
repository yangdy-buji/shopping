import { request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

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

export const CHARGE_MODE_LABELS: Record<string, string> = { FIXED: t("固定运费"), BY_WEIGHT: t("按重量（oz）"), BY_QUANTITY: t("按件数") };
/** 中国站（cn-#47）按公斤录入，库里仍是盎司。 */
export const chargeModeLabels = (china: boolean): Record<string, string> =>
  china ? { ...CHARGE_MODE_LABELS, BY_WEIGHT: t("按重量（kg）") } : CHARGE_MODE_LABELS;
export const DELIVERY_BY_LABELS: Record<string, string> = { PLATFORM: t("平台配送"), SELLER: t("商家配送") };
export const SERVICE_LEVEL_LABELS: Record<string, string> = { STANDARD: t("标准"), EXPEDITED: t("加急") };
