import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t as tr } from "../../i18n";

type S = AdminComponents["schemas"];
export type WarehouseItem = S["WarehouseItem"];
export type WarehouseDetail = S["WarehouseDetail"];
export type WarehouseSaveRequest = S["WarehouseSaveRequest"];
export type WarehouseServiceArea = S["WarehouseServiceArea"];
export type SourcingRuleItem = S["SourcingRuleItem"];
export type SourcingRuleChain = S["SourcingRuleChain"];
export type SourcingSimulateRequest = S["SourcingSimulateRequest"];
export type SourcingSimulation = S["SourcingSimulation"];
export type SourcingLogItem = S["SourcingLogItem"];
export type WarehouseShipFrom = S["WarehouseShipFrom"];
export type ShipFromSaveRequest = S["ShipFromSaveRequest"];
export type ProvinceTransitItem = S["ProvinceTransitItem"];

const base = "/api/admin/v1/inventory";

/** 仓库管理与选仓规则接口（员工以自营商家视角，seller_id = 1）。 */
export const warehouseApi = {
  list: () => request<WarehouseItem[]>(`${base}/warehouses`),
  detail: (id: string) => request<WarehouseDetail>(`${base}/warehouses/${id}`),
  create: (body: WarehouseSaveRequest) => request<S["WarehouseCreated"]>(`${base}/warehouses`, { method: "POST", body }),
  update: (id: string, body: WarehouseSaveRequest) => request<void>(`${base}/warehouses/${id}`, { method: "PUT", body }),
  changeStatus: (id: string, status: string) =>
    request<void>(`${base}/warehouses/${id}/status`, { method: "POST", body: { status } }),
  replaceAreas: (id: string, areas: WarehouseServiceArea[]) =>
    request<void>(`${base}/warehouses/${id}/service-areas`, { method: "PUT", body: { areas } }),
  shipFrom: (id: string) => request<WarehouseShipFrom>(`${base}/warehouses/${id}/ship-from`),
  saveShipFrom: (id: string, body: ShipFromSaveRequest) =>
    request<void>(`${base}/warehouses/${id}/ship-from`, { method: "PUT", body }),
  provinceTransit: (id: string) => request<ProvinceTransitItem[]>(`${base}/warehouses/${id}/province-transit`),
  replaceProvinceTransit: (id: string, rows: ProvinceTransitItem[]) =>
    request<void>(`${base}/warehouses/${id}/province-transit`, { method: "PUT", body: { rows } }),
  ruleChain: () => request<SourcingRuleChain>(`${base}/sourcing/rule-chain`),
  saveRuleChain: (body: SourcingRuleChain) => request<void>(`${base}/sourcing/rule-chain`, { method: "PUT", body }),
  simulate: (body: SourcingSimulateRequest) =>
    request<SourcingSimulation>(`${base}/sourcing/simulate`, { method: "POST", body }),
  logs: (p: { page: number; size: number; bizNo?: string }) =>
    request<S["PageResultSourcingLogItem"]>(`${base}/sourcing/logs?${qs(p)}`),
};

/** 规则码的中文名（设计“选仓规则”）。 */
export const RULE_LABELS: Record<string, string> = {
  WHOLE_ORDER: tr("整单优先"),
  NEAREST_ZONE: tr("就近（运费分区）"),
  CUTOFF: tr("赶得上截单"),
  COVERAGE_DAYS: tr("库存覆盖天数"),
  WAREHOUSE_PRIORITY: tr("仓库优先级"),
  // 中国站（cn-#35）：按仓到收货省份的时效天数
  NEAREST_PROVINCE: tr("就近（省份时效）"),
};

/** "WA, OR, ZIP3:941, !AK" ⇄ 配送区域：! 前缀为排除；纯两位字母为州，3 位数字为 ZIP3，5 位数字为 ZIP5。 */
export function parseAreas(text: string): WarehouseServiceArea[] {
  return text
    .split(/[,\s]+/)
    .map((t) => t.trim())
    .filter(Boolean)
    .map((t) => {
      const excluded = t.startsWith("!");
      const code = (excluded ? t.slice(1) : t).toUpperCase();
      const areaType = /^\d{5}$/.test(code) ? "ZIP5" : /^\d{3}$/.test(code) ? "ZIP3" : "STATE";
      return { areaType, areaCode: code, excluded };
    });
}

export function formatAreas(areas: WarehouseServiceArea[] | undefined): string {
  return (areas ?? []).map((a) => `${a.excluded ? "!" : ""}${a.areaCode}`).join(", ");
}
