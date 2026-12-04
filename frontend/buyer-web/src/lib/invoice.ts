import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type InvoiceView = S["InvoiceView"];
export type InvoiceRecord = S["RecordView"];
export type InvoiceTitleInput = S["InvoiceTitleInput"];

const BASE = "/api/buyer/v1/invoices";

/** 电子发票（中国站 C3-4c 接口，买家页 C4-2c1，cn-#45）：按子单申请或改抬头，子单完成后开具。 */
export const invoiceApi = {
  list: (limit = 50) => request<InvoiceView[]>(`${BASE}?limit=${limit}`),
  get: (orderNo: string) =>
    request<InvoiceView>(`${BASE}/${encodeURIComponent(orderNo)}`),
  apply: (orderNo: string, title: InvoiceTitleInput) =>
    request<InvoiceView>(`${BASE}/${encodeURIComponent(orderNo)}`, {
      method: "PUT",
      body: title,
    }),
};

/** 可下载的蓝票（已开具、未红冲），新的在前。 */
export function issuedBlue(v: InvoiceView | null | undefined): InvoiceRecord[] {
  return (v?.records ?? []).filter(
    (r) => r.type === "BLUE" && r.status === "ISSUED",
  );
}

/** 还能改抬头：开具中不能改；开具后最多改一次（服务端同样校验）。 */
export function canChangeTitle(v: InvoiceView): boolean {
  if (v.status === "ISSUING" || v.status === "CANCELED") return false;
  return v.status !== "ISSUED" || (v.titleChanges ?? 0) < 1;
}

/** 单位抬头税号：15–20 位数字或大写字母（统一社会信用代码 18 位）。 */
export function validTaxNo(s: string): boolean {
  return /^[0-9A-Z]{15,20}$/.test(s);
}

/**
 * 发票接口的金额是 common Money（amount 为数字，currency 实际序列化为币种代码字符串；OpenAPI 把它描述成对象）：
 * 换成展示用的 { amount: "12.30", currency: "CNY" }。
 */
export function moneyOf(
  m: InvoiceRecord["amount"],
): { amount?: string; currency?: string } | undefined {
  if (!m || m.amount == null) return undefined;
  const c = m.currency as unknown;
  const currency =
    typeof c === "string"
      ? c
      : (c as { currencyCode?: string } | undefined)?.currencyCode;
  return { amount: Number(m.amount).toFixed(2), currency };
}
