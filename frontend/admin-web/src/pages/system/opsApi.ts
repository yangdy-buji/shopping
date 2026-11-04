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
  replayAftersaleTimeout: (no: string) =>
    request<unknown>(`/api/admin/v1/aftersales/${encodeURIComponent(no)}/replay-timeout`, { method: "POST" }),
};

/** 交易流程查看（管理后台 #23，权限 system:config，变更 iteration-5 #252）。 */
export const flowApi = {
  list: () => request<FlowItem[]>("/api/admin/v1/system/flows"),
};

/** 通知模板与映射（管理后台 #15，权限 notification:template，变更 iteration-5 #246–#248）。 */
export const notifyApi = {
  templates: () => request<NotifyTemplateItem[]>(`${notify}/templates`),
  template: (code: string, channel: string) => request<NotifyTemplateDetail>(tpl(code, channel)),
  saveDraft: (code: string, channel: string, body: { subject?: string; body: string; expectedDraftUpdatedAt?: string }) =>
    request<NotifyTemplateDetail>(tpl(code, channel, "/draft"), { method: "PUT", body }),
  publish: (code: string, channel: string, draftVersion: number, expectedDraftUpdatedAt?: string) =>
    request<NotifyTemplateDetail>(tpl(code, channel, "/publish"), { method: "POST", body: { draftVersion, expectedDraftUpdatedAt } }),
  preview: (code: string, channel: string, subject: string | undefined, body: string) =>
    request<NotifyPreview>(tpl(code, channel, "/preview"), { method: "POST", body: { subject, body } }),
  mappings: () => request<NotifyMappingItem[]>(`${notify}/mappings`),
  updateMapping: (id: string, enabled: boolean, channels: string[], version: number) =>
    request<NotifyMappingItem>(`${notify}/mappings/${id}`, { method: "PUT", body: { enabled, channels, version } }),
};
