import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type Asset = S["AgtAssetResponse"];
export type AssetPage = S["AgtAssetPage"];
export type AssetUsage = S["AgtAssetUsage"];
export type SetLicenseRequest = S["AgtSetLicenseRequest"];
export type LicenseChange = S["AgtLicenseChangeResponse"];
export type ContentCheck = S["AgtContentCheckResponse"];
export type Violation = S["AgtViolation"];

export const LICENSE_SCOPES = ["SITE", "SOCIAL_ORGANIC", "SOCIAL_PAID", "FEED"] as const;
export type LicenseScope = (typeof LICENSE_SCOPES)[number];

const base = "/api/admin/v1/agent";

export type AssetQuery = { source?: string; status?: string; scope?: string; page: number; size: number };

/**
 * 公共素材库与内容红线检查（平台 SPI 计划 G1，变更 platform-spi #700–#719）：权限 agent:asset；改授权带 Idempotency-Key（后端写审计）。
 */
export const agentApi = {
  assets: (q: AssetQuery) => {
    const p = new URLSearchParams({ page: String(q.page), size: String(q.size) });
    if (q.source) p.set("source", q.source);
    if (q.status) p.set("status", q.status);
    if (q.scope) p.set("scope", q.scope);
    return request<AssetPage>(`${base}/assets?${p.toString()}`);
  },
  usages: (assetId: string) => request<AssetUsage[]>(`${base}/assets/${encodeURIComponent(assetId)}/usages`),
  setLicense: (assetId: string, body: SetLicenseRequest) =>
    request<LicenseChange>(`${base}/assets/${encodeURIComponent(assetId)}/license`, {
      method: "PUT",
      body,
      idempotencyKey: newIdempotencyKey(),
    }),
  contentCheck: (text: string) => request<ContentCheck>(`${base}/content-check`, { method: "POST", body: { text } }),
};
