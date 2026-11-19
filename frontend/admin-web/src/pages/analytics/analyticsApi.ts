import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type ChannelRow = S["ChannelRowResponse"];
export type DailyPoint = S["DailyPointResponse"];
export type SelfReportedRow = S["SelfReportedRowResponse"];
export type Funnel = S["FunnelResponse"];
export type ShortLink = S["ShortLinkResponse"];
export type CreateShortLink = S["CreateShortLinkRequest"];

export type Model = "LAST_NON_DIRECT" | "FIRST" | "LINEAR";
export type Level = "SOURCE" | "CAMPAIGN" | "CONTENT";

const base = "/api/admin/v1/analytics";
const qs = (p: Record<string, string>) => new URLSearchParams(p).toString();

/**
 * 流量分析（平台 SPI 计划 K1 短链、K3 报表；变更 platform-spi #400–#439）：报表 analytics:read，短链 analytics:link。
 * 日期为业务日（America/Los_Angeles）yyyy-MM-dd，含两端。
 */
export const analyticsApi = {
  channels: (from: string, to: string, model: Model, level: Level) =>
    request<ChannelRow[]>(`${base}/channels?${qs({ from, to, model, level })}`),
  daily: (from: string, to: string, model: Model) => request<DailyPoint[]>(`${base}/daily?${qs({ from, to, model })}`),
  selfReported: (from: string, to: string) => request<SelfReportedRow[]>(`${base}/self-reported?${qs({ from, to })}`),
  funnel: (from: string, to: string) => request<Funnel>(`${base}/funnel?${qs({ from, to })}`),
  shortLinks: () => request<ShortLink[]>(`${base}/short-links`),
  createShortLink: (body: CreateShortLink) =>
    request<ShortLink>(`${base}/short-links`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  disableShortLink: (id: string) => request<ShortLink>(`${base}/short-links/${encodeURIComponent(id)}/disable`, { method: "POST" }),
};
