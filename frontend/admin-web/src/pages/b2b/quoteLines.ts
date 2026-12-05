import { formatMoney } from "@yuanyuan/api-client";
import type { InquiryCardData, Quote } from "./opportunityApi";
import { OPP_LIMITS } from "./opportunityApi";

/** 报价编辑器里的一行。 */
export interface LineValues {
  listingId?: string;
  refNo?: string;
  title?: string;
  quantity?: number | null;
  unit?: string;
  unitPrice?: string;
  /** 已保存版本的单价低于底价（b2b-#44，只提示不给数值）；savedPrice 是那次保存的单价，改了价就不再提示。 */
  belowFloor?: boolean;
  savedPrice?: string;
}

/** 这组商机里还没发送、可改的草稿（最多一份）。 */
export const latestDraft = (quotes?: Quote[]) => (quotes ?? []).find((q) => !q.sent && q.editable);

export const formatQuoteTotal = (q: Quote) => (q.total?.amount ? formatMoney({ amount: q.total.amount, currency: q.total.currency ?? "USD" }) : "—");

/** 写第一份报价时，按询盘里的商品带出明细（去重；数量、单价由业务员填）。标题跟询盘语言。 */
export function prefillLines(inquiries?: InquiryCardData[]): LineValues[] {
  const seen = new Set<string>();
  const out: LineValues[] = [];
  for (const i of inquiries ?? [])
    for (const x of i.items ?? []) {
      const key = x.slug ?? x.refNo ?? "";
      if (seen.has(key) || out.length >= OPP_LIMITS.quoteLines) continue;
      seen.add(key);
      const title = i.language === "zh" ? x.title?.zh || x.title?.en : x.title?.en || x.title?.zh;
      out.push({ refNo: x.refNo, title: title || x.slug });
    }
  return out;
}
