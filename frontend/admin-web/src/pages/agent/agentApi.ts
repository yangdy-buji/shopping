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

export type InboxItem = S["InboxItemView"];
export type InboxPageResult = S["AgentInboxPage"];
export type BatchApproveItem = S["AgentBatchApproveItem"];
export type PolicyNode = S["PolicyNodeView"];
export type ActionItem = S["AgentActionItem"];
export type Switches = S["AgentSwitches"];
export type SubmitResult = S["ActionSubmitResult"];
export type AiUsage = S["AgentAiUsage"];
export type AiRoleUsage = S["AgentAiRoleUsage"];

const inbox = "/api/admin/v1/agent/inbox";
const policies = "/api/admin/v1/agent/policies";
const enc = encodeURIComponent;
/** 生成的类型里字段都是可选的；这些值来自列表，缺失时按空值传给后端（返回 4xx）。 */
type Id = number | undefined;
type Code = string | undefined;

export type InboxQuery = { status?: string; type?: string; actionCode?: string; source?: string; page?: number; size?: number };
export type InboxActionOption = S["AgentInboxActionOption"];
export type PatrolRule = S["PatrolRuleView"];
export type PatrolRun = S["PatrolRun"];

function query(q: InboxQuery): string {
  const p = new URLSearchParams();
  if (q.status) p.set("status", q.status);
  if (q.type) p.set("type", q.type);
  if (q.actionCode) p.set("actionCode", q.actionCode);
  if (q.source) p.set("source", q.source);
  p.set("page", String(q.page ?? 1));
  p.set("size", String(q.size ?? 20));
  return p.toString();
}

/**
 * 公共素材库与内容红线检查（平台 SPI 计划 G1，变更 platform-spi #700–#719）：权限 agent:asset；改授权带 Idempotency-Key（后端写审计）。
 *
 * AI 动作网关（平台 SPI 计划 N2，变更 platform-spi #520–#539）：收件箱「待我处理」（agent:inbox）与「自动化级别」（agent:policy）。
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

  inbox: (q: InboxQuery) => request<InboxPageResult>(`${inbox}?${query(q)}`),
  inboxActions: () => request<InboxActionOption[]>(`${inbox}/actions`),
  patrolRules: () => request<PatrolRule[]>(`${base}/patrol/rules`),
  setPatrolRule: (code: Code, enabled: boolean) =>
    request<PatrolRule>(`${base}/patrol/rules/${enc(code ?? "")}`, { method: "PUT", body: { enabled } }),
  runPatrol: () => request<PatrolRun>(`${base}/patrol/run`, { method: "POST", body: {} }),
  convertFinding: (itemId: Id) => request<SubmitResult>(`${base}/patrol/findings/${itemId}/convert`, { method: "POST", body: {} }),
  approve: (id: Id) => request<InboxItem>(`${inbox}/${id}/approve`, { method: "POST", body: {} }),
  approveWithEdit: (id: Id, inputJson: string) =>
    request<InboxItem>(`${inbox}/${id}/approve-with-edit`, { method: "POST", body: { inputJson } }),
  reject: (id: Id, reason: string, note?: string) =>
    request<InboxItem>(`${inbox}/${id}/reject`, { method: "POST", body: { reason, note } }),
  batchApprove: (itemIds: number[]) =>
    request<BatchApproveItem[]>(`${inbox}/batch-approve`, { method: "POST", body: { itemIds } }),
  rollback: (runId: Id) => request<InboxItem>(`${inbox}/runs/${runId}/rollback`, { method: "POST", body: {} }),

  actions: () => request<ActionItem[]>(`${policies}/actions`),
  tree: (actionCode: string) => request<PolicyNode[]>(`${policies}?actionCode=${enc(actionCode)}`),
  setPolicy: (body: {
    actionCode: Code;
    bizCode: Code;
    level: string;
    limits: Record<string, number>;
    shadow: boolean;
    version?: number;
    reason?: string;
  }) => request(`${policies}`, { method: "PUT", body }),
  removePolicy: (actionCode: string, bizCode: Code, version: Id, reason?: string) =>
    request(`${policies}/remove`, { method: "POST", body: { actionCode, bizCode, version, reason } }),
  switches: () => request<Switches>(`${policies}/switches`),
  setSuggestOnly: (enabled: boolean, version: Id, reason?: string) =>
    request<Switches>(`${policies}/suggest-only`, { method: "POST", body: { enabled, version, confirm: true, reason } }),
  submit: (body: { actionCode: Code; bizCode: string; inputJson: string; evidence?: string }, idempotencyKey: string) =>
    request<SubmitResult>(`${policies}/submit`, { method: "POST", body, idempotencyKey }),

  /** 本业务月 AI 花费（只读，agent:policy 或 report:dashboard；变更 5-#795）。 */
  aiUsage: () => request<AiUsage>(`${base}/ai-usage`),
};
