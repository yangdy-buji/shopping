import { type AdminComponents, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type JobStatusItem = S["JobStatusItem"];
export type JobRunItem = S["JobRunItem"];
export type FlowItem = S["FlowItem"];
export type FlowStageItem = S["FlowStageItem"];
export type NotifyTemplateItem = S["NotifyTemplateItem"];
export type NotifyTemplateDetail = S["NotifyTemplateDetail"];
export type NotifyTemplateVersion = S["NotifyTemplateVersion"];
export type NotifyMappingItem = S["NotifyMappingItem"];
export type NotifyPreview = S["NotifyPreview"];
export type JobReplayResult = S["JobReplayResult"];
export type EventDeadLetterItem = S["EventDeadLetterItem"];
export type NotifySendLogItem = S["NotifySendLogItem"];
export type NotifyBroadcastItem = S["NotifyBroadcastItem"];
export type ConsentConfigView = S["ConsentConfigView"];

type RunPage = { items?: JobRunItem[]; total?: number };

const jobs = "/api/admin/v1/system/jobs";
const notify = "/api/admin/v1/notification";
const tpl = (code: string, channel: string, suffix = "") =>
  `${notify}/templates/${encodeURIComponent(code)}/${encodeURIComponent(channel)}${suffix}`;

/** 定时任务（管理后台 #16，权限 system:job，变更 iteration-5 #240–#242）。 */
export const jobApi = {
  list: () => request<JobStatusItem[]>(jobs),
  runs: (job: string | undefined, page: number) =>
    request<RunPage>(`${jobs}/runs?${new URLSearchParams({ ...(job ? { job } : {}), page: String(page), size: "20" })}`),
  run: (job: string, reason?: string) =>
    request<{ runId?: string }>(`${jobs}/${encodeURIComponent(job)}/run`, { method: "POST", body: { reason } }),
  /** 按单号重放（与任务同一逐单方法，读时判定；变更 iteration-5 #533）。 */
  replay: (job: string, bizNo: string, reason: string) =>
    request<JobReplayResult>(`${jobs}/${encodeURIComponent(job)}/replay`, { method: "POST", body: { bizNo, reason } }),
};

/** 事件死信（定时任务页的页签，权限 system:job，变更 iteration-5 #822）：补投到上限被放弃的事件，查看与重投。 */
const deadLetters = "/api/admin/v1/ops/event-dead-letters";
export const eventDeadLetterApi = {
  list: (page: number) =>
    request<{ items?: EventDeadLetterItem[]; total?: number }>(`${deadLetters}?${new URLSearchParams({ page: String(page), size: "20" })}`),
  requeue: (id: string) => request<{ id?: string }>(`${deadLetters}/${encodeURIComponent(id)}/requeue`, { method: "POST" }),
};

/** 交易流程查看（管理后台 #23，权限 system:config，变更 iteration-5 #252）。 */
export const flowApi = {
  list: () => request<FlowItem[]>("/api/admin/v1/system/flows"),
};

/** 通知模板与映射（管理后台 #15，权限 notification:template，变更 iteration-5 #246–#248）。 */
export const notifyApi = {
  templates: () => request<NotifyTemplateItem[]>(`${notify}/templates`),
  template: (code: string, channel: string, locale = "en-US") => request<NotifyTemplateDetail>(tpl(code, channel, `?locale=${locale}`)),
  saveDraft: (code: string, channel: string, body: { subject?: string; body: string; expectedDraftUpdatedAt?: string }, locale = "en-US") =>
    request<NotifyTemplateDetail>(tpl(code, channel, `/draft?locale=${locale}`), { method: "PUT", body }),
  publish: (code: string, channel: string, draftVersion: number, expectedDraftUpdatedAt?: string, locale = "en-US") =>
    request<NotifyTemplateDetail>(tpl(code, channel, `/publish?locale=${locale}`), { method: "POST", body: { draftVersion, expectedDraftUpdatedAt } }),
  preview: (code: string, channel: string, subject: string | undefined, body: string, locale = "en-US") =>
    request<NotifyPreview>(tpl(code, channel, `/preview?locale=${locale}`), { method: "POST", body: { subject, body } }),
  /** 新建语言版本：复制来源语言的生效版本为草稿（变更 iteration-5 #529）。 */
  createLocale: (code: string, channel: string, locale: string, sourceLocale = "en-US") =>
    request<NotifyTemplateDetail>(tpl(code, channel, "/locales"), { method: "POST", body: { locale, sourceLocale } }),
  mappings: () => request<NotifyMappingItem[]>(`${notify}/mappings`),
  /** filterExpr 不传 = 不改，空串 = 清除（变更 iteration-5 #528）。 */
  updateMapping: (id: string, enabled: boolean, channels: string[], version: number, filterExpr?: string) =>
    request<NotifyMappingItem>(`${notify}/mappings/${id}`, { method: "PUT", body: { enabled, channels, version, filterExpr } }),
  /** 发送日志（权限 notification:log，查询记审计；变更 iteration-5 #530）。 */
  searchLog: (q: Record<string, string>, page: number) =>
    request<{ items?: NotifySendLogItem[]; total?: number }>(`${notify}/send-log?${new URLSearchParams({ ...q, page: String(page), size: "20" })}`),
  broadcasts: () => request<NotifyBroadcastItem[]>(`${notify}/broadcasts`),
};

/** 同意层（CMP，权限 privacy:handle；变更 iteration-5 #531）。 */
export const consentApi = {
  get: () => request<ConsentConfigView>("/api/admin/v1/privacy/consent-config"),
  update: (body: { bannerEnabled: boolean; title: string; body: string; version: number; reason?: string }) =>
    request<ConsentConfigView>("/api/admin/v1/privacy/consent-config", { method: "PUT", body }),
};
