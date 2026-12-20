import { type AdminComponents, request } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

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
  PENDING: { label: t("待审核"), color: "orange" },
  PUBLISHED: { label: t("已发布"), color: "green" },
  REJECTED: { label: t("未通过"), color: "red" },
  DELETED: { label: t("已删除"), color: "default" },
};

export const REJECT_REASON: Record<string, string> = {
  PERSONAL_INFO: t("含个人信息"),
  PROFANITY: t("脏话或辱骂"),
  LINK_OR_AD: t("链接或广告"),
  NOT_ABOUT_PRODUCT: t("与商品无关"),
  FAKE_OR_PAID: t("虚假或付费评价"),
  ILLEGAL: t("违法内容"),
  SPAM: t("垃圾内容"),
  OTHER: t("其他（违反评价规则）"),
};

export const RULE_CODE: Record<string, string> = {
  PII: t("个人信息"),
  LINK_AD: t("链接广告"),
  PROFANITY: t("敏感词"),
  OFF_TOPIC: t("无关内容"),
};

export const RELATION: Record<string, string> = { BUYER: t("买家"), EMPLOYEE: t("员工"), AFFILIATE: t("关联方") };

export function time(v?: string) {
  return v ? formatSiteTime(v) : "—";
}
