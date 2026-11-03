import { type AdminComponents, request } from "@yuanyuan/api-client";
import { qs } from "../../api";

type S = AdminComponents["schemas"];
export type ReviewTask = S["CrTask"];
export type ReviewRow = S["CrReview"];
export type ReviewDetail = S["CrDetail"];

const base = "/api/admin/v1/customer-reviews";

export interface ReviewFilter {
  status?: string;
  star?: number;
  replied?: string;
  familyId?: string;
}

/** 评价管理（迭代 5 切片 5B；权限 review:moderate 审核与身份标注、review:reply 商家回复）。 */
export const reviewApi = {
  queue: (page: number) =>
    request<{ items?: ReviewTask[]; total?: number }>(`${base}/queue?${qs({ page, size: 20 })}`),
  list: (f: ReviewFilter, page: number) =>
    request<{ items?: ReviewRow[]; total?: number }>(`${base}?${qs({ ...f, page, size: 20 })}`),
  detail: (id: string) => request<ReviewDetail>(`${base}/${id}`),
  reasons: () => request<S["CrRejectReasons"]>(`${base}/reject-reasons`),
  decide: (id: string, pass: boolean, reasonCode?: string, rejectedImageIds: string[] = []) =>
    request<ReviewDetail>(`${base}/${id}/decision`, { method: "POST", body: { pass, reasonCode, rejectedImageIds } }),
  relation: (id: string, relation: string) =>
    request<ReviewDetail>(`${base}/${id}/author-relation`, { method: "POST", body: { relation } }),
  reply: (id: string, content: string) =>
    request<ReviewDetail>(`${base}/${id}/reply`, { method: "POST", body: { content } }),
};

export const REVIEW_STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: "待审核", color: "orange" },
  PUBLISHED: { label: "已发布", color: "green" },
  REJECTED: { label: "未通过", color: "red" },
  DELETED: { label: "已删除", color: "default" },
};

export const REJECT_REASON: Record<string, string> = {
  PERSONAL_INFO: "含个人信息",
  PROFANITY: "脏话或辱骂",
  LINK_OR_AD: "链接或广告",
  NOT_ABOUT_PRODUCT: "与商品无关",
  FAKE_OR_PAID: "虚假或付费评价",
  ILLEGAL: "违法内容",
  SPAM: "垃圾内容",
  OTHER: "其他（违反评价规则）",
};

export const RULE_CODE: Record<string, string> = {
  PII: "个人信息",
  LINK_AD: "链接广告",
  PROFANITY: "敏感词",
  OFF_TOPIC: "无关内容",
};

export const RELATION: Record<string, string> = { BUYER: "买家", EMPLOYEE: "员工", AFFILIATE: "关联方" };

export function time(v?: string) {
  return v ? new Date(v).toLocaleString("zh-CN") : "—";
}
