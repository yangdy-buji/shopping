import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { qs } from "../../api";

type S = AdminComponents["schemas"];
export type CaseItem = S["CsCaseItem"];
export type CasePage = S["CsCasePage"];
export type CaseDetail = S["CsCaseDetail"];
export type TimelineItem = S["CsTimelineItem"];
export type Sidebar = S["CsSidebar"];
export type CompensationItem = S["CsCompensationItem"];
export type CompensationPage = S["CsCompensationPage"];
export type ApprovalRule = S["CsApprovalRuleItem"];
export type Money = { amount?: string; currency?: string };

const base = "/api/admin/v1/cs";

export interface CaseFilter {
  statuses?: string;
  types?: string;
  sla?: string;
  keyword?: string;
  mine?: boolean;
}

export interface CompensationFilter {
  status?: string;
  sourceType?: string;
  orderNo?: string;
}

/** 客服工作台与赔付单接口（权限：cs:case / cs:compensation / cs:compensation:approve / cs:compensation:payout）。 */
export const csApi = {
  cases: (f: CaseFilter, page: number) =>
    request<CasePage>(`${base}/cases?${qs({ ...f, mine: f.mine ? "true" : undefined, page, size: 20 })}`),
  detail: (caseNo: string) => request<CaseDetail>(`${base}/cases/${encodeURIComponent(caseNo)}`),
  assign: (caseNo: string, assigneeId?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/assign`, { method: "POST", body: { assigneeId } }),
  transfer: (caseNo: string, targetQueue: string, reason?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/transfer`, { method: "POST", body: { targetQueue, reason } }),
  /** 游客工单的联系方式（理由必填，记审计 cs:contact:view；一期收尾 A5） */
  revealContact: (caseNo: string, reason: string) =>
    request<{ caseNo?: string; email?: string; name?: string }>(`${base}/cases/${encodeURIComponent(caseNo)}/contact/reveal`, {
      method: "POST",
      body: { reason },
    }),
  note: (caseNo: string, content: string, visibleTo: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notes`, { method: "POST", body: { content, visibleTo } }),
  status: (caseNo: string, target: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/status`, { method: "POST", body: { target } }),
  resolve: (caseNo: string, resolutionCode: string, summary?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/resolve`, { method: "POST", body: { resolutionCode, summary } }),
  reopen: (caseNo: string, reason?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/reopen`, { method: "POST", body: { reason } }),
  link: (caseNo: string, orderNo?: string, aftersaleNo?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/link`, { method: "POST", body: { orderNo, aftersaleNo } }),
  createCompensation: (body: S["CsCompensationRequest"]) =>
    request<S["CsNoResponse"]>(`${base}/compensations`, { method: "POST", body }),
  compensations: (f: CompensationFilter, page: number) =>
    request<CompensationPage>(`${base}/compensations?${qs({ ...f, page, size: 20 })}`),
  approve: (no: string, approved: boolean, comment?: string) =>
    request<void>(`${base}/compensations/${encodeURIComponent(no)}/approve`, { method: "POST", body: { approved, comment } }),
  payout: (no: string, payoutRef: string) =>
    request<void>(`${base}/compensations/${encodeURIComponent(no)}/payout`, { method: "POST", body: { payoutRef } }),
  rules: () => request<ApprovalRule[]>(`${base}/compensation-rules`),
};

export const CASE_STATUS: Record<string, { label: string; color: string }> = {
  NEW: { label: "新建", color: "blue" },
  ASSIGNED: { label: "处理中", color: "processing" },
  WAIT_REQUESTER: { label: "等待买家", color: "orange" },
  WAIT_SELLER: { label: "等待商家", color: "orange" },
  WAIT_INTERNAL: { label: "等待内部", color: "gold" },
  RESOLVED: { label: "已解决", color: "green" },
  CLOSED: { label: "已关闭", color: "default" },
  REOPENED: { label: "已重开", color: "magenta" },
};

export const CASE_TYPE: Record<string, string> = {
  INQUIRY: "咨询",
  COMPLAINT: "投诉",
  REPORT: "举报",
  IP_NOTICE: "侵权通知",
  DISPUTE_LINK: "售后升级",
};

export const COMP_STATUS: Record<string, { label: string; color: string }> = {
  PENDING_APPROVAL: { label: "待审批", color: "orange" },
  APPROVED: { label: "已通过", color: "blue" },
  PAID: { label: "已发放", color: "green" },
  PENDING_PAYOUT: { label: "待登记打款", color: "gold" },
  REJECTED: { label: "已驳回", color: "red" },
  CANCELLED: { label: "已取消", color: "default" },
};

export const RESOLUTION_CODES: Record<string, string> = {
  ANSWERED: "已解答",
  ORDER_CHANGED: "已改单",
  VIA_AFTERSALE: "经售后处理",
  COMPENSATED: "已赔付",
  REJECTED: "不予支持",
  DUPLICATE: "重复工单",
};

export function money(m?: Money) {
  return m?.amount ? `$${m.amount}` : "—";
}

export function time(v?: string) {
  return v ? new Date(v).toLocaleString("zh-CN") : "—";
}

/** 兼容既有调用：同 api-client 的 errorMessage。 */
export const errorText = errorMessage;

/** 处理时限剩余：已超时 / 即将超时（2 小时内）/ 正常。 */
export function slaState(item: Pick<CaseItem, "slaFirstResponseAt" | "slaResolveAt">, now = Date.now()) {
  const deadline = item.slaFirstResponseAt ?? item.slaResolveAt;
  if (!deadline) return { label: "—", color: "default" };
  const left = new Date(deadline).getTime() - now;
  if (left < 0) return { label: "已超时", color: "red" };
  if (left < 2 * 3600 * 1000) return { label: "即将超时", color: "orange" };
  return { label: `${Math.floor(left / 3600000)} 小时`, color: "green" };
}
