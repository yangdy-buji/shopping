import { request, type BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";
import type { Translator } from "@/i18n/types";
import { formatDate } from "@/lib/format";
import { SITE_BUSINESS_ZONE } from "@/lib/site";

type T = Translator<"lib.vouchers">;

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
export function voucherStatusText(v: Pick<Voucher, "status" | "refunding" | "remainingUses" | "totalUses">, t: T): string {
  if (v.refunding) return t("refundInProgress");
  switch (v.status) {
    case "UNUSED":
      return t("readyToUse");
    case "PARTIALLY_USED":
      return t("usesLeft", { remaining: String(v.remainingUses), total: String(v.totalUses) });
    case "USED_UP":
      return t("usedUp");
    case "REFUNDED":
      return t("refunded");
    case "EXPIRED":
      return t("expired");
    default:
      return v.status ?? "";
  }
}

/** 退款政策说明（购买前与券面都要可见）。 */
export function refundPolicyText(policy: string | undefined, t: T): string {
  switch (policy) {
    case "NON_REFUNDABLE":
      return t("nonRefundable");
    case "ANYTIME":
      return t("refundAnytime");
    default:
      return t("refundAuto");
  }
}

export function credentialStatusText(c: Pick<Credential, "status">, t: T): string {
  switch (c.status) {
    case "SENT":
      return t("notViewedYet");
    case "VIEWED":
      return t("viewed");
    case "REFUNDING":
      return t("refundInProgress");
    case "VOIDED":
      return t("noLongerValid");
    default:
      return c.status ?? "";
  }
}

/** 到期日（站点业务日）。 */
export function validToText(validTo: string | undefined, t: T, locale: string = DEFAULT_LOCALE, zone: string = SITE_BUSINESS_ZONE): string {
  if (!validTo) return "";
  return t("validUntil", {
    date: formatDate(validTo, locale, { month: "short", day: "numeric", year: "numeric", timeZone: zone }),
  });
}
