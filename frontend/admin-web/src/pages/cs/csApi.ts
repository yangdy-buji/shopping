import { moneyText } from "../../site";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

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
export type Complaint = S["CsComplaint"];
export type Notice = S["CsNotice"];
export type RuleRequest = S["CsRuleRequest"];
export type CounterNoticeRequest = S["CsCounterNoticeRequest"];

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
    request<{ caseNo?: string; email?: string; name?: string; phone?: string; address?: string }>(`${base}/cases/${encodeURIComponent(caseNo)}/contact/reveal`, {
      method: "POST",
      body: { reason },
    }),
  /** 回复游客：发到工单联系邮箱（坐席看不到地址），requestId 幂等（变更 iteration-5 #551）。 */
  replyGuest: (caseNo: string, requestId: string, content: string) =>
    request<{ caseNo?: string; deliveryStatus?: string }>(`${base}/cases/${encodeURIComponent(caseNo)}/guest-reply`, {
      method: "POST",
      body: { requestId, content },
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
  // ---- 投诉与举报（迭代 5 切片 5D；投诉 cs:complaint，侵权通知 cs:ip_notice）
  rule: (caseNo: string, body: RuleRequest) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/ruling`, { method: "POST", body }),
  reviewNotice: (caseNo: string, complete: boolean, reason?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/review`, { method: "POST", body: { complete, reason } }),
  takedown: (caseNo: string, offerIds: string[]) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/takedown`, { method: "POST", body: { offerIds } }),
  counterNotice: (caseNo: string, body: CounterNoticeRequest) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/counter`, { method: "POST", body }),
  rightsHolderAction: (caseNo: string, reason?: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/rights-holder-action`, { method: "POST", body: { reason } }),
  decideNotice: (caseNo: string, restore: boolean, reason: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/decision`, { method: "POST", body: { restore, reason } }),
  revealCounterContact: (caseNo: string, reason: string) =>
    request<S["CsCounterContact"]>(`${base}/cases/${encodeURIComponent(caseNo)}/notice/counter-contact/reveal`, {
      method: "POST",
      body: { reason },
    }),
  releaseLegalHold: (caseNo: string, reason: string) =>
    request<void>(`${base}/cases/${encodeURIComponent(caseNo)}/legal-hold/release`, { method: "POST", body: { reason } }),
};

export const COMPLAINT_REASON: Record<string, string> = {
  QUALITY: t("质量问题"),
  COUNTERFEIT: t("仿冒"),
  NOT_AS_DESCRIBED: t("与描述不符"),
  DELIVERY: t("配送"),
  SERVICE_ATTITUDE: t("服务态度"),
  SAFETY: t("安全隐患"),
  OTHER: t("其他"),
};

export const NOTICE_KIND: Record<string, string> = {
  PROHIBITED_ITEM: t("违禁品"),
  COUNTERFEIT: t("仿冒"),
  COPYRIGHT: t("版权（DMCA）"),
  TRADEMARK: t("商标"),
  OTHER: t("其他"),
};

export const NOTICE_STAGE: Record<string, { label: string; color: string }> = {
  RECEIVED: { label: t("已受理"), color: "blue" },
  TAKEN_DOWN: { label: t("已下架"), color: "orange" },
  SELLER_NOTIFIED: { label: t("已下架并通知商家"), color: "orange" },
  COUNTER_RECEIVED: { label: t("收到反通知"), color: "gold" },
  WAITING_PERIOD: { label: t("反通知等待期"), color: "gold" },
  RESTORED: { label: t("已恢复"), color: "green" },
  UPHELD: { label: t("维持下架"), color: "red" },
  REJECTED: { label: t("已驳回"), color: "default" },
};

export const CASE_STATUS: Record<string, { label: string; color: string }> = {
  NEW: { label: t("新建"), color: "blue" },
  ASSIGNED: { label: t("处理中"), color: "processing" },
  WAIT_REQUESTER: { label: t("等待买家"), color: "orange" },
  WAIT_SELLER: { label: t("等待商家"), color: "orange" },
  WAIT_INTERNAL: { label: t("等待内部"), color: "gold" },
  RESOLVED: { label: t("已解决"), color: "green" },
  CLOSED: { label: t("已关闭"), color: "default" },
  REOPENED: { label: t("已重开"), color: "magenta" },
};

/** 工单渠道、请求方、时间线事件与操作方走字典显示（UAT §6.2 第 9 条，变更 iteration-5 #756）；未登记的值原样显示。 */
export const CASE_CHANNEL: Record<string, string> = {
  WEB: t("网站"),
  EMAIL: t("邮件"),
  CHAT: t("在线聊天"),
  PHONE: t("电话"),
  SYSTEM: t("系统"),
};

/** 处理时限策略的渠道：* 表示所有渠道（cs_sla_policy.channel，变更 iteration-5 #758）。 */
export const POLICY_CHANNEL: Record<string, string> = { ...CASE_CHANNEL, "*": t("全部渠道") };

/** 处理时限升级通知的角色（cs_sla_policy.escalation[].notifyRole，UAT 复核，变更 iteration-5 #762）；未登记的原样显示。 */
export const NOTIFY_ROLE: Record<string, string> = {
  CS_AGENT: t("客服"),
  CS_LEAD: t("客服主管"),
  CS_MANAGER: t("客服经理"),
  FINANCE: t("财务"),
  LEGAL: t("法务"),
};

export const REQUESTER_TYPE: Record<string, string> = {
  BUYER: t("买家"),
  SELLER: t("商家"),
  RIGHTS_HOLDER: t("权利人"),
  GUEST: t("游客"),
};

export const CASE_ACTOR: Record<string, string> = {
  BUYER: t("买家"),
  SELLER: t("商家"),
  AGENT: t("客服"),
  ADMIN: t("员工"),
  GUEST: t("游客"),
  RIGHTS_HOLDER: t("权利人"),
  SYSTEM: t("系统"),
};

export const CASE_EVENT: Record<string, string> = {
  CREATED: t("创建"),
  ASSIGNED: t("分派"),
  TRANSFERRED: t("转队列"),
  STATUS_CHANGED: t("状态变更"),
  NOTE: t("内部备注"),
  REPLY: t("回复"),
  REQUESTER_REPLY: t("请求方回复"),
  LINKED: t("关联单据"),
  CONVERSATION_LINKED: t("关联外部会话"),
  COMPENSATION: t("赔付"),
  RESOLVED: t("结案"),
  REOPENED: t("重开"),
  RATED: t("评价"),
  RULED: t("投诉判定"),
  TAKEDOWN: t("下架处置"),
  SLA_BREACHED: t("超出时限"),
};

export const CASE_TYPE: Record<string, string> = {
  INQUIRY: t("咨询"),
  COMPLAINT: t("投诉"),
  REPORT: t("举报"),
  IP_NOTICE: t("侵权通知"),
  DISPUTE_LINK: t("售后升级"),
};

export const COMP_STATUS: Record<string, { label: string; color: string }> = {
  PENDING_APPROVAL: { label: t("待审批"), color: "orange" },
  APPROVED: { label: t("已通过"), color: "blue" },
  PAID: { label: t("已发放"), color: "green" },
  PENDING_PAYOUT: { label: t("待登记打款"), color: "gold" },
  REJECTED: { label: t("已驳回"), color: "red" },
  CANCELLED: { label: t("已取消"), color: "default" },
};

export const RESOLUTION_CODES: Record<string, string> = {
  ANSWERED: t("已解答"),
  ORDER_CHANGED: t("已改单"),
  VIA_AFTERSALE: t("经售后处理"),
  COMPENSATED: t("已赔付"),
  REJECTED: t("不予支持"),
  DUPLICATE: t("重复工单"),
  TAKEN_DOWN: t("已下架"),
  RESTORED: t("已恢复"),
};

/** 通用结案可选的结案码（下架 / 恢复只由投诉判定与通知处置产生）。 */
export const MANUAL_RESOLUTION_CODES = Object.fromEntries(
  Object.entries(RESOLUTION_CODES).filter(([k]) => k !== "TAKEN_DOWN" && k !== "RESTORED"),
);

export const money = (m?: Money) => moneyText(m);

export function time(v?: string) {
  return v ? formatSiteTime(v) : "—";
}

/** 兼容既有调用：同 api-client 的 errorMessage。 */
export const errorText = errorMessage;

/** 处理时限剩余：已超时 / 即将超时（2 小时内）/ 正常。 */
export function slaState(item: Pick<CaseItem, "slaFirstResponseAt" | "slaResolveAt">, now = Date.now()) {
  const deadline = item.slaFirstResponseAt ?? item.slaResolveAt;
  if (!deadline) return { label: "—", color: "default" };
  const left = new Date(deadline).getTime() - now;
  if (left < 0) return { label: t("已超时"), color: "red" };
  if (left < 2 * 3600 * 1000) return { label: t("即将超时"), color: "orange" };
  return { label: t("{{value}} 小时", { value: Math.floor(left / 3600000) }), color: "green" };
}
