"use client";

import { useTranslations } from "next-intl";

/**
 * 支付宝（中国站 C3-2，cn-#32）：网页端走电脑网站支付。提交后服务端返回 nextAction = REDIRECT_URL（签好的支付宝收银台地址），浏览器整页跳过去；
 * 付款后支付宝把浏览器带回结果页（return_url），结果页带 sync 查单，以异步通知与查单为准。小程序与 App 不出支付宝选项。
 */

/** 收银台选项里有支付宝（provider = alipay）。 */
export function alipayOffered(options: { method?: string; provider?: string }[] | null | undefined): boolean {
  return (options ?? []).some((o) => o?.method === "ALIPAY" && o?.provider === "alipay");
}

/** 提交订单 / 重新支付的 paymentMethod 字段：支付宝不带前端令牌。 */
export function alipayMethodBody() {
  return { methodType: "ALIPAY" };
}

/** 提交结果里的跳转地址（nextAction.type = REDIRECT_URL，只认 http / https）；没有返回 null。 */
export function redirectOf(r: { paymentStatus?: string; nextAction?: { type?: string; value?: string } | null }): string | null {
  const url = r.paymentStatus === "REQUIRES_ACTION" && r.nextAction?.type === "REDIRECT_URL" ? r.nextAction.value : undefined;
  return url && /^https?:\/\//i.test(url) ? url : null;
}

/** 整页跳到支付宝收银台（单独成函数，测试里替换）。 */
export const browser = {
  go(url: string) {
    window.location.assign(url);
  },
};

/** 支付区说明：跳到支付宝付款。 */
export function AlipayNote() {
  const t = useTranslations("trade.alipay");
  return <p className="text-sm text-ink-muted" data-testid="alipay-note">{t("note")}</p>;
}
