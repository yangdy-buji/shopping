import { moneyText } from "../../site";
import { type AdminComponents, errorMessage, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t as tr } from "../../i18n";

type S = AdminComponents["schemas"];
export type PromotionItem = S["PromotionItem"];
export type PromotionRequest = S["PromotionRequest"];
export type TemplateItem = S["PromoTemplateItem"];
export type TemplateRequest = S["PromoTemplateRequest"];
export type IssueBatch = S["PromoIssueBatchItem"];
export type CodeBatch = S["PromoCodeBatchItem"];
export type CodeItem = S["PromoCodeItem"];
export type CouponItem = S["PromoCouponItem"];
export type Stats = S["PromoStatsItem"];
export type Money = { amount?: string; currency?: string };

const base = "/api/admin/v1/promotion";

/** 营销中心接口（员工以自营商家视角；新建带 Idempotency-Key，网络重试不重复建）。 */
export const promotionApi = {
  promotions: (page: number, f: { type?: string; status?: string } = {}) =>
    request<S["PageResultPromotionItem"]>(`${base}/promotions?${qs({ ...f, page, size: 20 })}`),
  savePromotion: (body: PromotionRequest, id?: string) =>
    id
      ? request<S["PromoIdResponse"]>(`${base}/promotions/${id}`, { method: "PUT", body })
      : request<S["PromoIdResponse"]>(`${base}/promotions`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  promotionStatus: (id: string, status: string) =>
    request<void>(`${base}/promotions/${id}/status`, { method: "POST", body: { status } }),
  templates: (page: number, f: { type?: string; status?: string } = {}) =>
    request<S["PageResultPromoTemplateItem"]>(`${base}/templates?${qs({ ...f, page, size: 20 })}`),
  saveTemplate: (body: TemplateRequest, id?: string) =>
    id
      ? request<S["PromoIdResponse"]>(`${base}/templates/${id}`, { method: "PUT", body })
      : request<S["PromoIdResponse"]>(`${base}/templates`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  templateStatus: (id: string, status: string) =>
    request<void>(`${base}/templates/${id}/status`, { method: "POST", body: { status } }),
  issue: (body: S["PromoIssueRequest"]) => request<IssueBatch>(`${base}/issues`, { method: "POST", body }),
  /** 上传名单 CSV（每行第一列为买家 id）：先签发预签名 PUT，再由浏览器直传对象存储，发券时提交 fileKey（变更 iteration-4 #385）。 */
  uploadIssueList: async (file: File): Promise<string> => {
    const t = await request<{ fileKey?: string; uploadUrl?: string; headers?: Record<string, string> }>(`${base}/issues/uploads`, {
      method: "POST",
      body: { contentLength: file.size },
    });
    const res = await fetch(t.uploadUrl ?? "", { method: "PUT", body: file, headers: { "Content-Type": "text/csv" } });
    if (!res.ok) throw new Error(tr("上传失败，请重试"));
    return t.fileKey ?? "";
  },
  generateCodes: (body: S["PromoGenerateCodesRequest"]) => request<CodeBatch>(`${base}/codes`, { method: "POST", body }),
  codes: (templateId: string, page = 1) => request<S["PageResultPromoCodeItem"]>(`${base}/codes?${qs({ templateId, page, size: 50 })}`),
  disableCode: (id: string) => request<void>(`${base}/codes/${id}/disable`, { method: "POST" }),
  coupons: (f: { buyerId?: string; templateId?: string }, page = 1) =>
    request<S["PageResultPromoCouponItem"]>(`${base}/coupons?${qs({ ...f, page, size: 20 })}`),
  voidCoupon: (id: string, reason: string) => request<void>(`${base}/coupons/${id}/void`, { method: "POST", body: { reason } }),
  stats: (refType: string, refId: string) => request<Stats>(`${base}/stats?${qs({ refType, refId })}`),
};

export const PROMOTION_TYPE: Record<string, string> = { ORDER_THRESHOLD: tr("满减"), FREE_SHIPPING: tr("满额包邮"), GIFT: tr("买赠") };
export const PROMOTION_STATUS: Record<string, { text: string; color?: string }> = {
  DRAFT: { text: tr("草稿") },
  SCHEDULED: { text: tr("未开始"), color: "blue" },
  ACTIVE: { text: tr("进行中"), color: "green" },
  PAUSED: { text: tr("已暂停"), color: "orange" },
  ENDED: { text: tr("已结束") },
};
export const COUPON_TYPE: Record<string, string> = { AMOUNT_OFF: tr("满额减"), PERCENT_OFF: tr("百分比"), SHIPPING_OFF: tr("运费券") };
export const DISTRIBUTION: Record<string, string> = { CLAIM: tr("领取"), ISSUE: tr("系统发放"), CODE: tr("优惠码") };
export const COUPON_STATUS: Record<string, string> = {
  AVAILABLE: tr("可用"),
  LOCKED: tr("锁定中"),
  USED: tr("已使用"),
  EXPIRED: tr("已过期"),
  VOIDED: tr("已作废"),
};

/** 券来源（CouponSource）与优惠码状态走字典显示（变更 iteration-5 #758）。 */
export const COUPON_SOURCE: Record<string, string> = {
  CLAIM: tr("买家领取"),
  ISSUE: tr("系统发放"),
  CODE: tr("优惠码兑换"),
  COMPENSATION: tr("客服赔付"),
};
export const CODE_STATUS: Record<string, string> = { ACTIVE: tr("可用"), DISABLED: tr("已停用"), EXHAUSTED: tr("已兑完") };

/** 表单金额 → 金额对象（空串为 undefined）；币种由页面按站点币种给（siteCurrency，中国站人民币）。 */
export function toMoney(amount: string | null | undefined, currency: string): Money | undefined {
  return amount && amount.trim() !== "" ? { amount: amount.trim(), currency } : undefined;
}

/** 美元金额：只为现有调用与测试保留，页面一律用 toMoney + 站点币种。 */
export function usd(amount?: string | null): Money | undefined {
  return toMoney(amount, "USD");
}

export const money = (m?: Money | null): string => moneyText(m);

/** 满减阶梯 / 包邮门槛的一句话描述。 */
export function describePromotion(p: PromotionItem): string {
  if (p.type === "FREE_SHIPPING") return tr("满 {{money}} 包邮", { money: money(p.freeShippingThreshold) });
  return (p.tiers ?? []).map((t) => tr("满 {{money}} 减 {{money2}}", { money: money(t.threshold), money2: money(t.discount) })).join("；");
}

/** 券面描述。 */
export function describeTemplate(t: TemplateItem): string {
  const threshold = t.threshold?.amount && t.threshold.amount !== "0.00" ? tr("满 {{money}} ", { money: money(t.threshold) }) : tr("无门槛 ");
  if (t.type === "PERCENT_OFF") return `${threshold}${tr("减 {{percent}}%", { percent: t.percentOff })}${t.maxDiscount ? tr("（封顶 {{money}}）", { money: money(t.maxDiscount) }) : ""}`;
  if (t.type === "SHIPPING_OFF") return `${threshold}${t.faceValue ? tr("运费减 {{money}}", { money: money(t.faceValue) }) : tr("免运费")}`;
  return tr("{{threshold}}减 {{money}}", { threshold, money: money(t.faceValue) });
}

/** datetime-local 输入（员工本地时区）↔ ISO。 */
export function toIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}

export function toLocal(iso?: string): string | undefined {
  if (!iso) return undefined;
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** 兼容既有调用：同 api-client 的 errorMessage。 */
export const errorText = errorMessage;
