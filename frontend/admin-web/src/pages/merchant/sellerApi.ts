import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";

type S = AdminComponents["schemas"];
export type Seller = S["SellerJson"];
export type SellerDetail = S["SellerDetailJson"];
export type SellerApplication = S["SellerApplicationAdminJson"];
export type SellerStaff = S["SellerStaffAdminJson"];
export type SellerPayout = S["SellerPayout"];
export type SellerAddress = S["SellerAddress"];

const base = "/api/admin/v1/merchant/sellers";
const post = <T>(path: string, body: unknown = {}) => request<T>(`${base}${path}`, { method: "POST", body });
const seg = encodeURIComponent;

/** 入驻商家（iteration-5 #1065）：邀请与暂停 merchant:manage，资质审核 merchant:review。 */
export const sellerApi = {
  list: (q: { status?: string; keyword?: string; pendingOnly?: boolean; page: number; size: number }) =>
    request<{ items?: Seller[]; total?: number }>(`${base}?${qs(q)}`),
  detail: (id: string) => request<SellerDetail>(`${base}/${seg(id)}`),
  invite: (body: S["InviteSellerRequest"]) => post<SellerDetail>("", body),
  resendInvite: (id: string) => post<SellerDetail>(`/${seg(id)}/resend-invite`),
  review: (applicationId: string, approved: boolean, note?: string) =>
    post<SellerDetail>(`/applications/${seg(applicationId)}/review`, { approved, note }),
  changeStatus: (id: string, status: string, reason: string) => post<SellerDetail>(`/${seg(id)}/status`, { status, reason }),
  applicationPayout: (applicationId: string) => post<SellerPayout>(`/applications/${seg(applicationId)}/payout`),
  document: (id: string, key: string) => request<{ url?: string }>(`${base}/${seg(id)}/document?${qs({ key })}`),
};
