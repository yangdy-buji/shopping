import { type AdminComponents, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type ConfigItem = S["ConfigItem"];
export type FlagItem = S["FlagItem"];
export type ConfigChangeResult = S["ConfigChangeResult"];

const base = "/api/admin/v1/system";

/** 系统设置 / 参数与功能开关（管理后台 #16，权限 system:config；一期收尾切片 F，变更 iteration-4 #396）。 */
export const configApi = {
  configs: () => request<ConfigItem[]>(`${base}/configs`),
  flags: () => request<FlagItem[]>(`${base}/feature-flags`),
  updateConfig: (key: string, value: string, version: number, reason?: string) =>
    request<ConfigChangeResult>(`${base}/configs/${encodeURIComponent(key)}`, { method: "PUT", body: { value, version, reason } }),
  updateFlag: (key: string, enabled: boolean, rules: string | undefined, version: number, reason?: string) =>
    request<ConfigChangeResult>(`${base}/feature-flags/${encodeURIComponent(key)}`, {
      method: "PUT",
      body: { enabled, rules, version, reason },
    }),
};
