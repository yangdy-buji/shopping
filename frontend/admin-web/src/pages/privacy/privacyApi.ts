import { type AdminComponents, request } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type PrivacyRequestRow = S["PrivacyRequestRow"];
export type PrivacyRequestPage = S["PageResultPrivacyRequestRow"];
export type PrivacyRequestDetail = S["PrivacyRequestDetail"];
export type PrivacyTask = S["TaskView"];
export type LegalHold = S["LegalHoldView"];
export type ConsentLookup = S["ConsentLookup"];
export type DataInventoryItem = S["DataInventoryItem"];

const base = "/api/admin/v1/privacy";

export interface PrivacyFilter {
  status?: string;
  type?: string;
  dueWithinDays?: number;
  requestNo?: string;
}

/** 隐私与同意（管理后台 #14，权限 privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）。 */
export const privacyApi = {
  list: (f: PrivacyFilter, page: number) => request<PrivacyRequestPage>(`${base}/requests?${qs({ ...f, page, size: 20 })}`),
  detail: (no: string) => request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}`),
  extend: (no: string, days: number, reason: string) =>
    request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}/extend`, { method: "POST", body: { days, reason } }),
  complete: (no: string, note?: string) =>
    request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}/complete`, { method: "POST", body: { note } }),
  reject: (no: string, reason: string) =>
    request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}/reject`, { method: "POST", body: { reason } }),
  retry: (no: string) => request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}/retry`, { method: "POST" }),
  markTask: (no: string, body: { module: string; action: string; status: string; note?: string }) =>
    request<PrivacyRequestDetail>(`${base}/requests/${encodeURIComponent(no)}/tasks/mark`, { method: "POST", body }),
  holds: (activeOnly: boolean) => request<LegalHold[]>(`${base}/holds?activeOnly=${activeOnly}`),
  createHold: (scopeType: string, scopeId: string, reason: string) =>
    request<LegalHold>(`${base}/holds`, { method: "POST", body: { scopeType, scopeId, reason } }),
  releaseHold: (holdNo: string, reason: string) =>
    request<LegalHold>(`${base}/holds/${encodeURIComponent(holdNo)}/release`, { method: "POST", body: { reason } }),
  consents: (subjectType: string, subjectId: string) =>
    request<ConsentLookup>(`${base}/consents?${qs({ subjectType, subjectId })}`),
  inventory: () => request<DataInventoryItem[]>(`${base}/inventory`),
};

export const TYPE_LABEL: Record<string, string> = {
  ACCESS: t("访问"),
  EXPORT: t("导出"),
  CORRECT: t("更正"),
  DELETE: t("删除 / 注销"),
  OPT_OUT_SALE: t("退出出售 / 共享"),
};

export const STATUS_LABEL: Record<string, { label: string; color: string }> = {
  RECEIVED: { label: t("已收到"), color: "default" },
  IN_PROGRESS: { label: t("处理中"), color: "processing" },
  COMPLETED: { label: t("已完成"), color: "green" },
  REJECTED: { label: t("已驳回"), color: "red" },
};

export const TASK_STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: t("待处理"), color: "default" },
  DONE: { label: t("已完成"), color: "green" },
  FAILED: { label: t("失败"), color: "red" },
  NOT_APPLICABLE: { label: t("不适用 / 保留"), color: "blue" },
};

/** 剩余天数的展示：≤ 7 天橙色、超期红色。 */
export function dueTag(daysLeft: number | undefined, open: boolean): { text: string; color: string } {
  if (!open || daysLeft === undefined) return { text: "-", color: "default" };
  if (daysLeft < 0) return { text: t("超期 {{value}} 天", { value: -daysLeft }), color: "red" };
  return { text: t("剩 {{daysLeft}} 天", { daysLeft }), color: daysLeft <= 7 ? "orange" : "default" };
}
