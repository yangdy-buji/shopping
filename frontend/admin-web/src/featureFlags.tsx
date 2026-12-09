import { useQuery } from "@tanstack/react-query";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { Alert } from "antd";

export type FlagStatusItem = AdminComponents["schemas"]["FlagStatusItem"];

/**
 * 后台页面关心的功能开关（与后端 system/FlagStatusController 的白名单一致；变更 iteration-5 #791）。
 * 一次请求全部取回、缓存 30 秒（与后端开关快照同周期），各页面与组件共用。
 */
export const KNOWN_FLAGS = [
  "supply.enabled",
  "supply.po.submit",
  "supply.sync",
  "supply.claims",
  "supply.wallet-recon",
  "supply.manual",
  "supply.offer-sync",
  "supply.handoff",
  "inventory.supplier-warehouse",
  "agent.assets",
  "analytics.shortlink",
] as const;
export type FlagKey = (typeof KNOWN_FLAGS)[number];

export const flagStatusApi = {
  status: () => request<FlagStatusItem[]>(`/api/admin/v1/system/flag-status?${new URLSearchParams({ keys: KNOWN_FLAGS.join(",") })}`),
};

function useFlagStatus() {
  return useQuery({ meta: { silentError: true }, queryKey: ["flag-status"], queryFn: flagStatusApi.status, staleTime: 30_000 });
}

/**
 * 所列开关中是否有关着的。加载中、查询失败或后端没返回该键时一律当作“不知道”，返回 false：不显示提示、不置灰按钮
 * （真正的拦截在后端，页面只是提前说明）。
 */
export function useFlagsOff(...keys: FlagKey[]): boolean {
  const q = useFlagStatus();
  if (!q.data) return false;
  return keys.some((k) => q.data.find((f) => f.key === k)?.enabled === false);
}

export type FeatureOffItem = { flags: FlagKey[]; message: string; description?: string };

/**
 * 功能开关未开启说明：按顺序找第一条“所列开关有关着的”，在页面顶部显示 Alert；都开着（或状态未知）不显示。
 * message / description 由调用方用 t("…") 写好传入（文案守护只认字面量）。
 */
export function FeatureOffNotice({ items, type = "warning" }: { items: FeatureOffItem[]; type?: "warning" | "info" }) {
  const q = useFlagStatus();
  const data = q.data;
  if (!data) return null;
  const hit = items.find((i) => i.flags.some((k) => data.find((f) => f.key === k)?.enabled === false));
  if (!hit) return null;
  return <Alert type={type} showIcon message={hit.message} description={hit.description} />;
}
