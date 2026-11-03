import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type Voucher = S["VoucherResponse"];
export type VoucherDetail = S["VoucherDetailResponse"];
export type VoucherPage = S["PageResultVoucherResponse"];
export type RedeemToken = S["RedeemTokenResponse"];
export type Credential = S["CredentialResponse"];
export type CredentialPage = S["PageResultCredentialResponse"];
export type CredentialSecret = S["CredentialSecretResponse"];
export type VoucherTab = "ACTIVE" | "USED" | "CLOSED";

/** 服务券与数字凭证（买家端“我的服务券”、订单详情查看券 / 凭证；迭代 5 切片 5A）。 */
export const voucherApi = {
  list: (tab: VoucherTab, page = 1) => request<VoucherPage>(`/api/buyer/v1/vouchers?tab=${tab}&page=${page}&size=20`),
  detail: (voucherNo: string) => request<VoucherDetail>(`/api/buyer/v1/vouchers/${encodeURIComponent(voucherNo)}`),
  token: (voucherNo: string) =>
    request<RedeemToken>(`/api/buyer/v1/vouchers/${encodeURIComponent(voucherNo)}/redeem-token`, { method: "POST" }),
  ofOrder: (orderNo: string) => request<Voucher[]>(`/api/buyer/v1/orders/${encodeURIComponent(orderNo)}/vouchers`),
  credentialsOfOrder: (orderNo: string) =>
    request<Credential[]>(`/api/buyer/v1/orders/${encodeURIComponent(orderNo)}/credentials`),
  credentials: (page = 1) => request<CredentialPage>(`/api/buyer/v1/credentials?page=${page}&size=20`),
  startStepUp: () => request<S["StepUpStartResponse"]>("/api/buyer/v1/auth/step-up/start", { method: "POST" }),
  verifyStepUp: (challengeId: string, code: string) =>
    request<S["StepUpVerifyResponse"]>("/api/buyer/v1/auth/step-up/verify", {
      method: "POST",
      body: { challengeId, code },
    }),
  viewCredential: (deliveryNo: string, verificationToken: string) =>
    request<CredentialSecret>(`/api/buyer/v1/credentials/${encodeURIComponent(deliveryNo)}/view`, {
      method: "POST",
      body: { verificationToken },
    }),
};

/** 券状态文案（买家视角）。 */
export function voucherStatusText(v: Pick<Voucher, "status" | "refunding" | "remainingUses" | "totalUses">): string {
  if (v.refunding) return "Refund in progress";
  switch (v.status) {
    case "UNUSED":
      return "Ready to use";
    case "PARTIALLY_USED":
      return `${v.remainingUses} of ${v.totalUses} uses left`;
    case "USED_UP":
      return "Used up";
    case "REFUNDED":
      return "Refunded";
    case "EXPIRED":
      return "Expired";
    default:
      return v.status ?? "";
  }
}

/** 退款政策说明（购买前与券面都要可见）。 */
export function refundPolicyText(policy: string | undefined): string {
  switch (policy) {
    case "NON_REFUNDABLE":
      return "Non-refundable.";
    case "ANYTIME":
      return "Unused uses can be refunded any time before the voucher expires.";
    default:
      return "Unused uses can be refunded any time, and are refunded automatically when the voucher expires.";
  }
}

export function credentialStatusText(c: Pick<Credential, "status">): string {
  switch (c.status) {
    case "SENT":
      return "Not viewed yet";
    case "VIEWED":
      return "Viewed";
    case "REFUNDING":
      return "Refund in progress";
    case "VOIDED":
      return "No longer valid";
    default:
      return c.status ?? "";
  }
}

/** 到期日（洛杉矶业务日）。 */
export function validToText(validTo: string | undefined): string {
  if (!validTo) return "";
  return `Valid until ${new Date(validTo).toLocaleDateString("en-US", {
    month: "short",
    day: "numeric",
    year: "numeric",
    timeZone: "America/Los_Angeles",
  })}`;
}
