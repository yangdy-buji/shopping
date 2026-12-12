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
  list: (f: PrivacyFilter, page: number, size = 20) => request<PrivacyRequestPage>(`${base}/requests?${qs({ ...f, page, size })}`),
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
  deleteOnBehalf: (userId: string, requestId: string, reason: string) =>
    request<PrivacyRequestDetail>(`${base}/requests/delete-on-behalf`, { method: "POST", body: { userId, requestId, reason } }),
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

/** 请求渠道、任务动作与模块、身份验证、法律保留范围、同意记录的用途 / 状态 / 来源走字典显示（变更 iteration-5 #758）；未登记的值原样显示。 */
export const REQUEST_CHANNEL: Record<string, string> = {
  ACCOUNT: t("账户中心"),
  WEB: t("网站表单"),
  EMAIL: t("邮件"),
  PHONE: t("电话"),
};

export const VERIFICATION_STATUS: Record<string, string> = {
  PENDING: t("待验证"),
  VERIFIED: t("已验证"),
  FAILED: t("验证失败"),
  NOT_REQUIRED: t("无需验证"),
};

export const TASK_ACTION: Record<string, string> = {
  EXPORT: t("导出"),
  DELETE: t("删除 / 匿名化"),
  CORRECT: t("更正"),
};

export const TASK_MODULE: Record<string, string> = {
  user: t("用户"),
  notification: t("通知"),
  cs: t("客服"),
  payment: t("支付"),
  product: t("商品评价"),
  fulfillment: t("履约"),
  trade: t("交易"),
};

export const HOLD_SCOPE: Record<string, string> = {
  USER: t("买家"),
  ORDER: t("订单"),
  CASE: t("客服工单"),
};

export const CONSENT_PURPOSE: Record<string, string> = {
  TERMS: t("服务条款"),
  PRIVACY_POLICY: t("隐私政策"),
  ANALYTICS: t("分析"),
  ADVERTISING: t("广告"),
  SALE_SHARING: t("出售 / 共享个人信息"),
  MARKETING_EMAIL: t("营销邮件"),
  MARKETING_SMS: t("营销短信"),
  MINIMUM_AGE: t("确认年满十四周岁"),
};

export const CONSENT_STATUS: Record<string, string> = {
  GRANTED: t("同意"),
  DENIED: t("拒绝"),
  WITHDRAWN: t("已撤回"),
};

export const CONSENT_SOURCE: Record<string, string> = {
  BANNER: t("Cookie 横幅"),
  FORM: t("偏好设置表单"),
  SIGN_UP: t("注册"),
  CHECKOUT: t("结算"),
  GPC: t("浏览器 GPC 信号"),
  UNSUBSCRIBE_LINK: t("退订链接"),
  SMS_REPLY: t("短信回复"),
};

/**
 * 保留说明：各模块处理器回执的固定英文句子（同时进入给买家的回执邮件，所以后端保持英文），多条以 “; ” 连接。
 * 后台逐句翻译，未登记的句子原样显示。句子以各模块 *PrivacyHandler 的常量为准。
 */
export const RETAINED_REASON: Record<string, string> = {
  "Compensation records are kept 7 years for accounting": t("赔付记录按会计要求保留 7 年"),
  "Support records under a legal hold are kept": t("法律保留中的客服记录不删除"),
  "Shipping and service records kept for carrier claims, warranty and tax (2 years)": t("物流与服务记录为承运商索赔、保修与税务保留 2 年"),
  "Service photos needed for a visit in progress or a legal hold are kept until it ends": t("进行中的上门服务或法律保留需要的服务照片保留到结束"),
  "Payment and refund records kept 7 years (tax, accounting, chargebacks)": t("支付与退款记录保留 7 年（税务、会计、拒付）"),
  "Payment data under a legal hold is kept": t("法律保留中的支付数据不删除"),
  "Reviews under a legal hold are kept": t("法律保留中的评价不删除"),
  "Order records kept 7 years for tax and accounting": t("订单记录按税务与会计要求保留 7 年"),
  "Consent and opt-out records, fraud-prevention and security logs are kept as permitted by law": t("同意与退出记录、反欺诈与安全日志依法保留"),
  "Email logs (2 years) and opt-out lists keep only hashed addresses": t("邮件日志（2 年）与退订名单只保留地址哈希"),
  "Kept under a legal hold": t("法律保留中，暂不删除"),
};

export function retainedText(v?: string | null): string {
  if (!v) return "-";
  return v
    .split("; ")
    .map((s) => RETAINED_REASON[s] ?? s)
    .join("；");
}

/** 剩余天数的展示：≤ 7 天橙色、超期红色。 */
export function dueTag(daysLeft: number | undefined, open: boolean): { text: string; color: string } {
  if (!open || daysLeft === undefined) return { text: "-", color: "default" };
  if (daysLeft < 0) return { text: t("超期 {{value}} 天", { value: -daysLeft }), color: "red" };
  return { text: t("剩 {{daysLeft}} 天", { daysLeft }), color: daysLeft <= 7 ? "orange" : "default" };
}
