"use client";

import QRCode from "qrcode";
import { useEffect, useState, useSyncExternalStore } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { inWechatBrowser, isMobileBrowser } from "@/lib/device";
import { tradeApi, type MoneyData } from "@/lib/trade";
import { browser } from "./alipay";
import { MoneyText } from "./parts";

/**
 * 微信支付（中国站 C3-1c，cn-#31）：网页端走扫码（Native）。提交后服务端返回 nextAction = QR_CODE（微信 code_url），本组件画二维码，
 * 每 2 秒按父单查支付结果（sync=true：服务端对等待买家操作的微信尝试先向微信查一次，回调丢失也能推进），付款成功即跳结果页。
 * 轮询有上限（MAX_POLLS 次，约 5 分钟）：到上限停止查询，提示二维码可能已过期，给出查看结果与重新支付的入口。
 * 结算页拿到二维码时把地址换成重新支付页（keepRepayUrl）：二维码只在组件 state 里，刷新后落在 /pay?parent=，再点一次即可重新出码。
 * 小程序端（JSAPI，wx.requestPayment）在小程序代码里调起，不经本组件。
 *
 * 手机微信内置浏览器（cn-#68）：扫码付不了（不支持长按与相册识别），走公众号 JSAPI。还没有公众号 openid 的买家，收银台选项带
 * clientConfig.payerAuthUrl：点付款先整页跳去微信静默授权、回来再点；提交后服务端返回 nextAction = WECHAT_JSAPI（调起参数包），
 * 用 WeixinJSBridge 调起支付，付完、取消或失败都去结果页查单。
 *
 * 手机浏览器（不在微信里，cn-#87）：走 H5 支付。商户号开通后收银台才列微信支付；提交后服务端返回 nextAction = REDIRECT_URL（微信付款页，
 * 5 分钟有效），与支付宝一样整页跳过去（redirectOf），微信付完或取消都回到结果页查单。
 */

const POLL_MS = 2000;
/** 轮询上限：150 次 × 2 秒 = 页面可见时约 5 分钟（页面不可见时不查也不计数）。 */
export const MAX_POLLS = 150;

/** 待支付父单的重新支付页地址。 */
export function repayHref(parent: string): string {
  return `/pay?parent=${encodeURIComponent(parent)}`;
}

/**
 * 结算页出了二维码之后把地址栏换成重新支付页（不跳转、不加历史记录，当前页面照常显示）：订单已经创建，二维码只存在组件 state，
 * 刷新结算页会丢；换了地址后刷新落在重新支付页，买家再点一次付款即可为同一父单重新出码。
 */
export function keepRepayUrl(parent: string): void {
  window.history.replaceState(window.history.state, "", repayHref(parent));
}

/** 中国站的微信支付渠道：wechatpay 收平台自营的钱，wechatpay-ecommerce 收入驻商家的钱（iteration-5 #1074），付款步骤一样。 */
const WECHAT_PROVIDERS = ["wechatpay", "wechatpay-ecommerce"];

/** 收银台选项里有微信支付。 */
export function wechatOffered(options: { method?: string; provider?: string }[] | null | undefined): boolean {
  return (options ?? []).some((o) => o?.method === "WECHAT_PAY" && WECHAT_PROVIDERS.includes(o?.provider ?? ""));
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

/** 手机微信内置浏览器里还没有公众号 openid 时，微信支付选项带的静默授权地址；没有返回 null。 */
export function wechatPayerAuthUrl(options: { method?: string; clientConfig?: Record<string, string> }[] | null | undefined): string | null {
  const url = (options ?? []).find((o) => o?.method === "WECHAT_PAY")?.clientConfig?.payerAuthUrl;
  return url && url.startsWith("/") && !url.startsWith("//") ? url : null;
}

/** 付款前：要先授权就整页跳去静默授权（回到当前页），返回 true，本次不提交。 */
export function authorizeWechatPayerFirst(
  options: { method?: string; clientConfig?: Record<string, string> }[] | null | undefined,
  body: { methodType: string },
): boolean {
  const url = body.methodType === "WECHAT_PAY" ? wechatPayerAuthUrl(options) : null;
  if (!url) return false;
  browser.go(`${url}?next=${encodeURIComponent(window.location.pathname + window.location.search)}`);
  return true;
}

/** 提交结果里的公众号 JSAPI 调起参数包（nextAction.type = WECHAT_JSAPI，JSON）；没有返回 null。 */
export function jsapiParamsOf(r: { paymentStatus?: string; nextAction?: { type?: string; value?: string } | null }): Record<string, string> | null {
  if (r.paymentStatus !== "REQUIRES_ACTION" || r.nextAction?.type !== "WECHAT_JSAPI" || !r.nextAction.value) return null;
  try {
    const p = JSON.parse(r.nextAction.value) as Record<string, string>;
    return p && typeof p === "object" && p.package ? p : null;
  } catch {
    return null;
  }
}

type Bridge = { invoke: (api: string, params: Record<string, string>, cb: (res: { err_msg?: string }) => void) => void };

/** 微信内置浏览器的 WeixinJSBridge（单独成对象，测试里替换）；页面刚打开时可能还没就绪，等 WeixinJSBridgeReady。 */
export const wechatBridge = {
  ready(): Promise<Bridge | null> {
    const w = window as unknown as { WeixinJSBridge?: Bridge };
    if (w.WeixinJSBridge) return Promise.resolve(w.WeixinJSBridge);
    return new Promise((resolve) => {
      const timer = window.setTimeout(() => resolve(null), 3000);
      document.addEventListener(
        "WeixinJSBridgeReady",
        () => {
          window.clearTimeout(timer);
          resolve(w.WeixinJSBridge ?? null);
        },
        { once: true },
      );
    });
  },
};

/** 用 WeixinJSBridge 调起公众号支付：ok 付款完成、cancel 买家取消、fail 失败或不在微信里。结果以服务端查单为准。 */
export async function invokeWechatJsapi(params: Record<string, string>): Promise<"ok" | "cancel" | "fail"> {
  const bridge = await wechatBridge.ready();
  if (!bridge) return "fail";
  return new Promise((resolve) => {
    bridge.invoke("getBrandWCPayRequest", params, (res) => {
      const msg = res?.err_msg ?? "";
      resolve(msg.endsWith(":ok") ? "ok" : msg.endsWith(":cancel") ? "cancel" : "fail");
    });
  });
}

/** UA 不会变：不订阅。 */
const subscribeNever = () => () => undefined;

/** 支付区说明：用微信扫码付款；在微信内置浏览器里是直接在微信里付（公众号 JSAPI，cn-#68）；手机浏览器是跳到微信付（H5 支付，cn-#87）。 */
export function WechatPayNote() {
  const t = useTranslations("trade.wechatPay");
  // 服务端渲染按电脑浏览器，水合后读 UA
  const note = useSyncExternalStore(
    subscribeNever,
    () => (inWechatBrowser() ? "noteInWechat" : isMobileBrowser() ? "noteOnPhone" : "note"),
    () => "note" as const,
  );
  return <p className="text-sm text-ink-muted" data-testid="wechat-pay-note">{t(note)}</p>;
}

/** 扫码付款面板：二维码 + 轮询；付款成功或买家点“已完成付款”时 onDone。 */
export function WechatQrPanel({
  codeUrl,
  parent,
  amount,
  onDone,
  maxPolls = MAX_POLLS,
}: {
  codeUrl: string;
  parent: string;
  /** 应付金额：扫码前让买家核对（微信付款页也会显示，但扫码前看不到） */
  amount?: MoneyData | null;
  onDone: () => void;
  /** 轮询次数上限（测试里调小） */
  maxPolls?: number;
}) {
  const t = useTranslations("trade.wechatPay");
  const [svg, setSvg] = useState("");
  // 轮询到上限：不再查询，二维码收起，改为提示与入口
  const [expired, setExpired] = useState(false);

  // 在结算页原地换出来，滚动位置还停在付款方式处，二维码会在屏幕外：回到顶部
  // 要加花括号：新版 Chrome 的 scrollTo 返回 Promise，直接返回会被 React 当成清理函数调用，付完款离开时整页报错
  useEffect(() => {
    window.scrollTo(0, 0);
  }, []);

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
    let polls = 0;
    const id = window.setInterval(() => {
      if (stopped || document.visibilityState !== "visible") return;
      if (polls >= maxPolls) {
        stopped = true;
        window.clearInterval(id);
        setExpired(true);
        return;
      }
      polls++;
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
  }, [parent, onDone, maxPolls]);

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
      {expired ? (
        <>
          <p role="alert" className="text-sm" data-testid="wechat-qr-expired">{t("expired")}</p>
          <Button asChild className="w-full">
            <a href={`/checkout/result?parent=${encodeURIComponent(parent)}`}>{t("checkResult")}</a>
          </Button>
          {/* 整页打开重新支付页（在重新支付页上即重新加载），由买家再点一次付款出新码 */}
          <Button asChild className="w-full" variant="secondary">
            <a href={repayHref(parent)}>{t("payAgain")}</a>
          </Button>
        </>
      ) : (
        <>
          <div
            role="img"
            aria-label={t("qrLabel")}
            className="mx-auto w-56 vs-box p-2"
            // 二维码 SVG 由 qrcode 库从服务端返回的微信 code_url 生成，不含用户输入
            dangerouslySetInnerHTML={{ __html: svg }}
          />
          <p className="text-center text-xs text-ink-muted">{t("scanHint")}</p>
          {/* 手机扫不了自己屏幕上的码，微信支付码也不支持相册识别（手机浏览器走 H5 支付、不出码，兜底提示）：用另一台手机扫或改用支付宝 */}
          {isMobileBrowser() && <p className="text-center text-xs text-ink-muted" data-testid="wechat-mobile-hint">{t("mobileHint")}</p>}
          <Button className="w-full" variant="secondary" onClick={onDone}>{t("done")}</Button>
        </>
      )}
    </section>
  );
}
