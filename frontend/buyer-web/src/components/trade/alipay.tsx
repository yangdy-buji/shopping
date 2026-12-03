"use client";

import { useSyncExternalStore } from "react";
import { useTranslations } from "next-intl";
import { inWechatBrowser } from "@/lib/device";

/**
 * 支付宝（中国站 C3-2，cn-#32）：电脑浏览器走电脑网站支付，手机浏览器（请求头 X-Client-Type: h5，C4-2b cn-#44）走手机网站支付。提交后服务端返回 nextAction = REDIRECT_URL（签好的支付宝收银台地址），浏览器整页跳过去；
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

/** UA 不会变：不订阅。 */
const subscribeNever = () => () => undefined;

/** 支付区说明：跳到支付宝付款；在微信内置浏览器里提示先用浏览器打开（微信不放行支付宝收银台，cn-#44）。 */
export function AlipayNote() {
  const t = useTranslations("trade.alipay");
  // 服务端渲染按不在微信里，水合后读 UA（不在 effect 里 setState）
  const wechat = useSyncExternalStore(subscribeNever, () => inWechatBrowser(), () => false);
  return (
    <>
      <p className="text-sm text-ink-muted" data-testid="alipay-note">{t("note")}</p>
      {wechat && (
        <p role="note" className="text-sm text-danger-600" data-testid="alipay-wechat-hint">
          {t("openInBrowser")}
        </p>
      )}
    </>
  );
}
