"use client";

import { errorMessage, formatMoney } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import {
  SITE_CURRENCY,
  cardUnavailable,
  isZeroAmount,
  paymentResultHref,
  tradeApi,
} from "@/lib/trade";
import { MoneyText } from "./parts";
import { PaymentForm, type PaymentHandle } from "./payment-form";
import {
  NEW_CARD,
  paymentMethodBody,
  SavedPaymentPicker,
  type PaymentChoice,
} from "./saved-payment-methods";
import {
  paypalApi,
  paypalConfig,
  paypalMethodBody,
  type PaymentOption,
  type PayPalConfig,
} from "@/lib/paypal";
import { PayPalButton } from "./paypal-button";
import { CardMinimumNotice, MethodTabs, type PayWith } from "./method-tabs";
import {
  authorizeWechatPayerFirst,
  cardOffered,
  invokeWechatJsapi,
  jsapiParamsOf,
  qrCodeOf,
  wechatMethodBody,
  wechatOffered,
  WechatPayNote,
  WechatQrPanel,
} from "./wechat-pay";
import {
  alipayMethodBody,
  alipayOffered,
  AlipayNote,
  browser,
  redirectOf,
} from "./alipay";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";

/** 待支付订单的重新支付页（从 orders-view 拆出）。 */
/** 重新支付（待付款订单“去支付”）：不延长付款时限；支付方式先收集再确认。 */
export function RepayView({ parent }: { parent: string }) {
  const tr = useTranslations("trade.ordersView");
  const [amount, setAmount] = useState<string | null>(null);
  // 应付币种以后端为准；没给时用本站币种（中国站人民币），不写死美元
  const [currency, setCurrency] = useState<string>(SITE_CURRENCY);
  const [deadline, setDeadline] = useState<string | undefined>(undefined);
  const locale = useLocale();
  const [error, setError] = useState<unknown>(null);
  const [attempt, retry] = useRetry(() => setError(null));
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 重新支付也可用已保存的卡（切片 P A28 的后续，接在订单“去支付”页）
  const [choice, setChoice] = useState<PaymentChoice>(NEW_CARD);
  const payment = useRef<PaymentHandle>(null);
  const router = useRouter();
  const [payWith, setPayWith] = useState<PayWith>("CARD");
  const [paypal, setPaypal] = useState<PayPalConfig | null>(null);
  // 应付 $0.01–$0.49 时据服务端选项判断卡是否可用（变更 iteration-5 #782）
  const [loadedOptions, setLoadedOptions] = useState<{ amount: string; options: PaymentOption[] | null } | null>(null);
  const optionsLoaded = !!amount && loadedOptions?.amount === amount;
  const noCard = cardUnavailable(amount, optionsLoaded ? loadedOptions?.options : null);
  // 微信支付（中国站 C3-1c）：路由给出时可选；没有卡也没有支付宝时缺省选微信支付
  const wechat = optionsLoaded && wechatOffered(loadedOptions?.options);
  // 支付宝（C3-2）：路由给出时可选，排在微信支付前；没有卡时缺省选支付宝
  const alipay = optionsLoaded && alipayOffered(loadedOptions?.options);
  const card = !(wechat || alipay) || cardOffered(optionsLoaded ? loadedOptions?.options : null);
  const method: PayWith = noCard ? "PAYPAL" : !card && payWith === "CARD" ? (alipay ? "ALIPAY" : "WECHAT_PAY") : payWith;
  const available: PayWith[] = [
    ...(card ? (["CARD"] as const) : []),
    ...(paypal ? (["PAYPAL"] as const) : []),
    ...(alipay ? (["ALIPAY"] as const) : []),
    ...(wechat ? (["WECHAT_PAY"] as const) : []),
  ];
  const [wechatQr, setWechatQr] = useState<string | null>(null);

  useEffect(() => {
    if (!amount || isZeroAmount(amount)) return;
    let live = true;
    paypalApi.options(amount, { parentOrderNo: parent }).then(
      (o) => {
        if (!live) return;
        setPaypal(paypalConfig(o));
        setLoadedOptions({ amount: amount, options: o });
      },
      () => {
        if (!live) return;
        setPaypal(null);
        setLoadedOptions({ amount: amount, options: null });
      },
    );
    return () => {
      live = false;
    };
  }, [amount, parent]);

  useEffect(() => {
    tradeApi.paymentResult(parent).then((r) => {
      if (r.status === "SUCCEEDED" || r.status === "CLOSED") {
        router.replace(`/checkout/result?parent=${encodeURIComponent(parent)}`);
        return;
      }
      setAmount(r.payAmount?.amount ?? "0");
      setCurrency(r.payAmount?.currency ?? SITE_CURRENCY);
      setDeadline(r.payDeadline);
    }, setError);
  }, [parent, router, attempt]);

  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (amount === null) return <PageSkeleton />;
  // 付款按钮带金额（与结算页 “Pay $x” 一致，买家验收）
  const payLabel = tr("payAmount", { amount: formatMoney({ amount, currency }, locale) });

  /** 零元单（变更 iteration-5 #781）：不收集支付方式，服务端内部记“无需支付”。 */
  const placeOrder = async () => {
    setBusy(true);
    setNotice(null);
    try {
      await tradeApi.pay(parent, undefined);
      router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
    } catch (e) {
      setNotice(errorMessage(e, tr("paymentFailed")));
    } finally {
      setBusy(false);
    }
  };

  /** 微信支付、支付宝：按下一步动作画二维码或整页跳到支付宝。 */
  const payInChannel = async (body: { methodType: string }) => {
    // 手机微信内置浏览器还没有公众号 openid：先去静默授权，回来再付（cn-#68）
    if (authorizeWechatPayerFirst(optionsLoaded ? loadedOptions?.options : null, body)) return;
    setBusy(true);
    setNotice(null);
    try {
      const r = await tradeApi.pay(parent, body);
      const redirect = redirectOf(r);
      if (redirect) {
        browser.go(redirect);
        return;
      }
      const jsapi = jsapiParamsOf(r);
      if (jsapi) {
        await invokeWechatJsapi(jsapi);
        router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
        return;
      }
      const codeUrl = qrCodeOf(r);
      if (codeUrl) {
        setWechatQr(codeUrl);
        return;
      }
      router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
    } catch (e) {
      setNotice(errorMessage(e, tr("paymentFailed")));
    } finally {
      setBusy(false);
    }
  };

  if (wechatQr) {
    return (
      <div className="max-w-md">
        <WechatQrPanel
          codeUrl={wechatQr}
          parent={parent}
          amount={{ amount, currency }}
          onDone={() => router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`)}
        />
      </div>
    );
  }

  const pay = async () => {
    if (!payment.current) return;
    setBusy(true);
    setNotice(null);
    try {
      const token = choice.savedMethodId ? { token: undefined } : await payment.current.createConfirmationToken();
      if (!choice.savedMethodId && !token.token) {
        setNotice(("error" in token && token.error) || tr("checkPaymentDetails"));
        return;
      }
      const r = await tradeApi.pay(parent, paymentMethodBody(choice, token.token));
      // 银行验证失败或取消也进结果页，带标记让结果页立即提示（review 2026-12-19 U-02）
      let actionFailed = false;
      if (r.paymentStatus === "REQUIRES_ACTION" && r.nextActionClientSecret) {
        actionFailed = !!(await payment.current.handleNextAction(r.nextActionClientSecret)).error;
      }
      router.push(paymentResultHref(parent, actionFailed));
    } catch (e) {
      setNotice(errorMessage(e, tr("paymentFailed")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-4">
      <h1 className="text-2xl font-semibold">{tr("completeYourPayment")}</h1>
      <p>{tr.rich("order2", { parent, moneyText: () => <MoneyText value={{ amount, currency }} /> })}
      </p>
      {deadline && !isZeroAmount(amount) && (
        <p className="text-sm" data-testid="pay-deadline">
          {tr("payByDeadline", { deadline: formatDateTime(deadline, locale, { dateStyle: "medium", timeStyle: "short" }) })}
        </p>
      )}
      {notice && <p role="alert" className="text-sm text-danger-600">{notice}</p>}
      {isZeroAmount(amount) ? (
        <>
          <p className="text-sm" data-testid="no-payment-needed">{tr("noPaymentNeeded")}</p>
          <Button loading={busy} onClick={placeOrder}>{tr("placeOrder")}</Button>
        </>
      ) : (
      <>
      {noCard && <CardMinimumNotice paypal={!!paypal} loaded={optionsLoaded} />}
      {!noCard && <MethodTabs value={method} onChange={setPayWith} available={available} />}
      {method === "WECHAT_PAY" && wechat ? (
        <>
          <WechatPayNote />
          <Button loading={busy} onClick={() => payInChannel(wechatMethodBody())}>{payLabel}</Button>
        </>
      ) : method === "ALIPAY" && alipay ? (
        <>
          <AlipayNote />
          <Button loading={busy} onClick={() => payInChannel(alipayMethodBody())}>{payLabel}</Button>
        </>
      ) : method === "PAYPAL" && paypal ? (
        <PayPalButton
          config={paypal}
          disabled={busy}
          createOrder={() => paypalApi.repayOrder(parent)}
          onApproved={async (orderId) => {
            setBusy(true);
            setNotice(null);
            try {
              await tradeApi.pay(parent, paypalMethodBody(orderId));
              router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
            } catch (e) {
              setNotice(errorMessage(e, tr("paymentFailed")));
            } finally {
              setBusy(false);
            }
          }}
          onError={setNotice}
        />
      ) : noCard ? (
        // 卡不可用且 PayPal 未就绪：不能付款，原因见上方说明
        <Button disabled>{tr("pay")}</Button>
      ) : (
        <>
          <SavedPaymentPicker value={choice} onChange={setChoice} />
          <div hidden={!!choice.savedMethodId}>
            <PaymentForm ref={payment} amount={amount} saveCard={choice.saveCard} />
          </div>
          <Button loading={busy} onClick={pay}>{payLabel}</Button>
        </>
      )}
      </>
      )}
    </div>
  );
}
