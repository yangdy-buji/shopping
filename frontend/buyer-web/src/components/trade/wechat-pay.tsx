"use client";

import QRCode from "qrcode";
import { useEffect, useState } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { isMobileBrowser } from "@/lib/device";
import { tradeApi, type MoneyData } from "@/lib/trade";
import { MoneyText } from "./parts";

/**
 * 微信支付（中国站 C3-1c，cn-#31）：网页端走扫码（Native）。提交后服务端返回 nextAction = QR_CODE（微信 code_url），本组件画二维码，
 * 每 2 秒按父单查支付结果（sync=true：服务端对等待买家操作的微信尝试先向微信查一次，回调丢失也能推进），付款成功即跳结果页。
 * 小程序端（JSAPI，wx.requestPayment）在小程序代码里调起，不经本组件。
 */

const POLL_MS = 2000;

/** 收银台选项里有微信支付（provider = wechatpay）。 */
export function wechatOffered(options: { method?: string; provider?: string }[] | null | undefined): boolean {
  return (options ?? []).some((o) => o?.method === "WECHAT_PAY" && o?.provider === "wechatpay");
}

/** 收银台选项里有卡（选项未加载时按有卡处理，与原行为一致）。 */
export function cardOffered(options: { method?: string }[] | null | undefined): boolean {
  return options == null || options.some((o) => o?.method === "CARD");
}

/** 提交订单 / 重新支付的 paymentMethod 字段：微信支付不带前端令牌，付款人 openid 由服务端按登录用户查。 */
export function wechatMethodBody() {
  return { methodType: "WECHAT_PAY" };
}

/** 提交结果里的扫码链接（nextAction.type = QR_CODE）；没有返回 null。 */
export function qrCodeOf(r: { paymentStatus?: string; nextAction?: { type?: string; value?: string } | null }): string | null {
  return r.paymentStatus === "REQUIRES_ACTION" && r.nextAction?.type === "QR_CODE" && r.nextAction.value
    ? r.nextAction.value
    : null;
}

/** 支付区说明：用微信扫码付款。 */
export function WechatPayNote() {
  const t = useTranslations("trade.wechatPay");
  return <p className="text-sm text-ink-muted" data-testid="wechat-pay-note">{t("note")}</p>;
}

/** 扫码付款面板：二维码 + 轮询；付款成功或买家点“已完成付款”时 onDone。 */
export function WechatQrPanel({
  codeUrl,
  parent,
  amount,
  onDone,
}: {
  codeUrl: string;
  parent: string;
  /** 应付金额：扫码前让买家核对（微信付款页也会显示，但扫码前看不到） */
  amount?: MoneyData | null;
  onDone: () => void;
}) {
  const t = useTranslations("trade.wechatPay");
  const [svg, setSvg] = useState("");

  useEffect(() => {
    let cancelled = false;
    QRCode.toString(codeUrl, { type: "svg", margin: 1, errorCorrectionLevel: "M" }).then(
      (s) => !cancelled && setSvg(s),
      () => undefined,
    );
    return () => {
      cancelled = true;
    };
  }, [codeUrl]);

  useEffect(() => {
    let stopped = false;
    const id = window.setInterval(() => {
      if (stopped || document.visibilityState !== "visible") return;
      tradeApi.paymentResult(parent, true).then(
        (r) => {
          if (!stopped && r.status !== "FAILED" && r.status !== "PROCESSING") {
            stopped = true;
            onDone();
          }
        },
        () => undefined,
      );
    }, POLL_MS);
    return () => {
      stopped = true;
      window.clearInterval(id);
    };
  }, [parent, onDone]);

  return (
    <section aria-label={t("scanToPay")} className="space-y-3 vs-card p-4" data-testid="wechat-qr">
      <h2 className="font-semibold">{t("scanToPay")}</h2>
      <p className="text-sm" data-testid="wechat-qr-summary">
        {amount && (
          <>
            {t("amount")} <strong><MoneyText value={amount} /></strong>{" · "}
          </>
        )}
        {t("orderNo", { parent })}
      </p>
      <div
        role="img"
        aria-label={t("qrLabel")}
        className="mx-auto w-56 vs-box p-2"
        // 二维码 SVG 由 qrcode 库从服务端返回的微信 code_url 生成，不含用户输入
        dangerouslySetInnerHTML={{ __html: svg }}
      />
      <p className="text-center text-xs text-ink-muted">{t("scanHint")}</p>
      {/* 手机浏览器扫不了自己屏幕上的码（H5 支付待商户号开通后评估，cn-#44）：提示截屏从相册识别或改用支付宝 */}
      {isMobileBrowser() && <p className="text-center text-xs text-ink-muted" data-testid="wechat-mobile-hint">{t("mobileHint")}</p>}
      <Button className="w-full" variant="secondary" onClick={onDone}>{t("done")}</Button>
    </section>
  );
}
