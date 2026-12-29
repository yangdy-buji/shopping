import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";

type S = AdminComponents["schemas"];
export type SellerBalance = S["SellerBalanceJson"];
export type SellerBill = S["SellerBillJson"];
export type SellerEntry = S["SellerEntryJson"];
export type SellerTransfer = S["SellerTransferJson"];
export type SellerPayout = S["SellerPayoutJson"];
export type SellerHold = S["SellerHoldJson"];
export type SellerAdjustment = S["SellerAdjustmentJson"];
export type CommissionRule = S["CommissionRuleJson"];
type Page<T> = { items?: T[]; total?: number };

const base = "/api/admin/v1/settlement/sellers";
const post = <T>(path: string, body?: unknown) => request<T>(`${base}${path}`, { method: "POST", body });
const seg = encodeURIComponent;

/** 商家结算（iteration-5 #1064）：查看 settlement:read，写操作 settlement:seller。 */
export const sellerSettlementApi = {
  balances: () => request<SellerBalance[]>(`${base}/balances`),
  bills: (q: { sellerId?: string; status?: string; page: number; size: number }) =>
    request<Page<SellerBill>>(`${base}/bills?${qs(q)}`),
  entries: (sellerId: string, q: { billNo?: string; status?: string; page: number; size: number }) =>
    request<Page<SellerEntry>>(`${base}/${seg(sellerId)}/entries?${qs(q)}`),
  createBill: (sellerId: string) => post<SellerBill>(`/${seg(sellerId)}/bills`),
  payBill: (billNo: string, body: { paidOn: string; reference: string }) => post<SellerBill>(`/bills/${seg(billNo)}/pay`, body),
  voidBill: (billNo: string, reason: string) => post<SellerBill>(`/bills/${seg(billNo)}/void`, { reason }),
  transferBill: (billNo: string) => post<SellerBill>(`/bills/${seg(billNo)}/transfer`),
  payout: (sellerId: string, refresh = false) => request<SellerPayout>(`${base}/${seg(sellerId)}/payout?${qs({ refresh: String(refresh) })}`),
  recover: (billNo: string, body: S["RecoverTransferRequest"]) => post<S["SellerTransferJson"]>(`/bills/${seg(billNo)}/recover`, body),
  holds: () => request<SellerHold[]>(`${base}/holds`),
  releaseHold: (h: SellerHold, reason: string) =>
    post<void>(`/holds/${seg(h.holdType ?? "")}/${seg(h.refNo ?? "")}/release`, { reason }),
  chargeDispute: (h: SellerHold, reason: string) => post<S["DisputeChargeJson"][]>(`/holds/DISPUTE/${seg(h.refNo ?? "")}/charge`, { reason }),
  adjustments: (q: { page: number; size: number }) => request<Page<SellerAdjustment>>(`${base}/adjustments?${qs(q)}`),
  createAdjustment: (sellerId: string, body: { amount: string; reason: string }) =>
    post<SellerAdjustment>(`/${seg(sellerId)}/adjustments`, body),
  reviewAdjustment: (no: string, approved: boolean) => post<SellerAdjustment>(`/adjustments/${seg(no)}/review`, { approved }),
  rules: () => request<CommissionRule[]>(`${base}/commission-rules`),
  saveRule: (body: S["SaveCommissionRuleRequest"]) => post<CommissionRule>("/commission-rules", body),
  retireRule: (id: string, reason: string) => post<void>(`/commission-rules/${seg(id)}/retire`, { reason }),
};
