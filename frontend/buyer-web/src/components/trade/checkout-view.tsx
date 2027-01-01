"use client";

import { ApiError, errorMessage, formatMoney } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { amount, track } from "@/lib/analytics";
import {
  SITE_CURRENCY,
  cardUnavailable,
  children,
  data,
  isZeroAmount,
  messagesFor,
  paymentResultHref,
  tradeApi,
  type Action,
  type MoneyData,
  type PageView,
} from "@/lib/trade";
import { usePage } from "@/lib/use-page";
import { collectionNoticeHref } from "@/lib/legal";
import { useSiteCountry, useSiteParams } from "@/components/site/site-params";
import { CheckoutServices } from "@/components/services/services";
import { CouponSection } from "./coupon-section";
import { Messages, MoneyText } from "./parts";
import { publishableKey } from "@/lib/stripe";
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
  keepRepayUrl,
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
import {
  Row,
  AddressSection,
  GroupSection,
  PromoSection,
  GiftSection,
  isUndeliverable,
} from "./checkout-sections";
import { FulfillModeSection } from "./fulfill-mode";

interface Summary {
  itemAmount?: MoneyData;
  orderPromo?: MoneyData;
  coupon?: MoneyData;
  freight?: MoneyData;
  shippingDiscount?: MoneyData;
  tax?: MoneyData;
  regulatoryFee?: MoneyData;
  payAmount?: MoneyData;
}

/**
 * 结算页（买家端 #7；专题“结算页与购物车组件化协议”）：sid 在地址栏，刷新恢复全部选择；地址、配送方式、数量、删行、选券、优惠码、礼物留言都是一次
 * 操作请求（版本冲突时用返回的最新组件树重渲染并提示）；点“Pay”先由 Payment Element 生成 ConfirmationToken 再提交订单，
 * 价格变化时弹出新明细，确认后再付款；需要 3DS 时完成验证后进入支付结果页。
 */
export function CheckoutView({ sid }: { sid: string }) {
  const locale = useLocale();
  const country = useSiteCountry();
  // 价内含税站点（中国站 cn-#37）税额为 0 时不显示“销售税”行（cn-#55）
  const { taxInclusive } = useSiteParams();
  const tg = useTranslations("common");
  const t = useTranslations("trade.checkoutView");
  const { page, setPage, run } = usePage();
  const [error, setError] = useState<unknown>(null);
  const [attempt, retry] = useRetry(() => setError(null));
  const [notice, setNotice] = useState<string | null>(null);
  const [agreed, setAgreed] = useState(false);
  const [askAgree, setAskAgree] = useState(false);
  const [priceChanged, setPriceChanged] = useState(false);
  const [paying, setPaying] = useState(false);
  // 风控 CHALLENGE 且启用人机验证时：完成挑战后带令牌重新提交（设计变更 iteration-4 #300）
  const challenge = useChallenge();
  const payment = useRef<PaymentHandle>(null);
  const [choice, setChoice] = useState<PaymentChoice>(NEW_CARD);
  // 支付方式（迭代 5 切片 5E）：卡（Stripe）或 PayPal；PayPal 只在后端路由给出时展示
  const [payWith, setPayWith] = useState<PayWith>("CARD");
  const [paypal, setPaypal] = useState<PayPalConfig | null>(null);
  // 服务端路由给出的收银台选项（null = 未加载或失败）：应付低于 $0.50 时据此判断卡是否可用（变更 iteration-5 #782）
  const [loadedOptions, setLoadedOptions] = useState<{ amount: string; options: PaymentOption[] | null } | null>(null);
  const router = useRouter();
  const payAmount = page ? data<Summary>(page.components?.["summary"]).payAmount?.amount : undefined;
  // 零元单（变更 iteration-5 #781）：应付为 0 不收集支付方式，直接下单；服务端以自己的金额为准
  const noPaymentNeeded = isZeroAmount(payAmount);
  // 应付 $0.01–$0.49：卡不可用（银行卡最低扣款），只给 PayPal 并说明；不改金额
  const optionsLoaded = !!payAmount && loadedOptions?.amount === payAmount;
  const noCard = cardUnavailable(payAmount, optionsLoaded ? loadedOptions?.options : null);
  // 微信支付（中国站 C3-1c）：路由给出时可选；没有卡也没有支付宝时缺省选微信支付
  const wechat = optionsLoaded && wechatOffered(loadedOptions?.options);
  // 支付宝（C3-2）：路由给出时可选，排在微信支付前；没有卡时缺省选支付宝
  const alipay = optionsLoaded && alipayOffered(loadedOptions?.options);
  const card = !(wechat || alipay) || cardOffered(optionsLoaded ? loadedOptions?.options : null);
  const method: PayWith = noCard ? "PAYPAL" : !card && payWith === "CARD" ? (alipay ? "ALIPAY" : "WECHAT_PAY") : payWith;
  // 中国站没有银行卡：选项到达前不画卡表单，否则会先闪一下“未配置支付”（cn-#76）
  const waitingOptions = country === "CN" && !optionsLoaded && !noPaymentNeeded;
  const available: PayWith[] = [
    ...(card ? (["CARD"] as const) : []),
    ...(paypal ? (["PAYPAL"] as const) : []),
    ...(alipay ? (["ALIPAY"] as const) : []),
    ...(wechat ? (["WECHAT_PAY"] as const) : []),
  ];
  // 微信扫码（提交后服务端返回的 code_url 与父单号）
  const [wechatQr, setWechatQr] = useState<{ codeUrl: string; parent: string } | null>(null);

  useEffect(() => {
    if (!payAmount || isZeroAmount(payAmount)) return;
    let live = true;
    paypalApi.options(payAmount, { checkout: sid }).then(
      (o) => {
        if (!live) return;
        setPaypal(paypalConfig(o));
        setLoadedOptions({ amount: payAmount, options: o });
      },
      () => {
        if (!live) return;
        setPaypal(null);
        setLoadedOptions({ amount: payAmount, options: null });
      },
    );
    return () => {
      live = false;
    };
  }, [payAmount, sid]);

  useEffect(() => {
    tradeApi.session(sid).then(setPage, (e) => {
      if (e instanceof ApiError && e.code === "CHECKOUT_SESSION_EXPIRED") {
        // 这次结算已经下单（手机跳支付 App 后浏览器重新加载了本页，或按了返回）：去支付结果页，不当作过期（cn-#140）
        const placed = e.details?.parentOrderNo;
        if (typeof placed === "string" && placed) {
          router.replace(paymentResultHref(placed));
          return;
        }
        // 会话过期按来源回到入口：立即购买回首页、再次购买回订单列表、其余回购物车
        const source = e.details?.source;
        router.replace(source === "BUY_NOW" ? "/" : source === "REORDER" ? "/orders" : "/cart");
        return;
      }
      setError(e);
    });
  }, [sid, setPage, router, attempt]);

  if (error && !page) return <ErrorState error={error} onRetry={retry} />;
  if (!page) return <PageSkeleton />;

  const adopt = (e: unknown) => {
    if (e instanceof ApiError && (e.code === "CHECKOUT_VERSION_CONFLICT" || e.code === "TRADE_PRICE_CHANGED") && e.details?.latest) {
      setPage(e.details.latest as PageView);
      const reasons = e.details?.reasons as string[] | undefined;
      // 只是买家选的参数被下架（变更 iteration-5 #488）：金额没变，不说价格变了，具体哪一行看行上的提示
      const optionOnly = reasons?.length === 1 && reasons[0] === "EXT_ATTR_DROPPED";
      setNotice(
        optionOnly ? t("optionDropped") : e.code === "TRADE_PRICE_CHANGED" ? t("pricesChanged") : t("pageUpdated"),
      );
      if (e.code === "TRADE_PRICE_CHANGED" && !optionOnly) setPriceChanged(true);
      return;
    }
    setNotice(errorMessage(e, tg("genericError")));
  };

  const apply = (actions: Action[]) => {
    setNotice(null);
    return run((seq, version) => tradeApi.checkoutActions(sid, version, seq, actions)).catch(adopt);
  };

  const summary = data<Summary>(page.components?.["summary"]);
  const fulfill = data<{ mode?: string; requiredTerms?: string[] }>(page.components?.["fulfillMode"]);
  const pickup = fulfill.mode === "PICKUP";
  // 自提要先勾选“逾期未取不退款”（cn-#144）；没勾选点付款时提示，不把按钮变灰
  const terms = fulfill.requiredTerms ?? [];
  const termsMissing = terms.length > 0 && !agreed;
  /** 可以付款返回 true；还没勾选时提示并返回 false。 */
  const agreedToPay = () => {
    if (!termsMissing) return true;
    setAskAgree(true);
    document.getElementById("pickup-terms")?.focus();
    return false;
  };
  const noAddress = !pickup && !!page.components?.["address"] && !data<{ shipTo?: unknown }>(page.components?.["address"]).shipTo;
  const undeliverable = country === "CN" && isUndeliverable(page);
  const bar = data<{ submittable?: boolean; submitToken?: string; orderCount?: number; blockReason?: string; payAmount?: MoneyData }>(
    page.components?.["submitBar"],
  );
  const groups = children(page, "page").filter((c) => c.type === "shopGroup");

  /** PayPal 批准后提交：与卡相同的 submit，paymentMethod = (PAYPAL, PayPal 订单号)；价格变化照常 TRADE_PRICE_CHANGED（未扣款），重新批准即可。 */
  const payWithPayPal = async (orderId: string) => {
    if (!summary.payAmount) return;
    setPaying(true);
    setNotice(null);
    try {
      track("add_payment_info", { currency: summary.payAmount.currency ?? SITE_CURRENCY, value: amount(summary.payAmount.amount), payment_type: "PAYPAL" });
      const r = await tradeApi.submit(sid, {
        expectVersion: page.version ?? 0,
        submitToken: bar.submitToken ?? "",
        expectedPayAmount: summary.payAmount,
        paymentMethod: paypalMethodBody(orderId),
        captchaToken: challenge.token,
        acceptedTermsVersions: terms.length > 0 ? terms : undefined,
      });
      challenge.reset();
      router.push(`/checkout/result?parent=${encodeURIComponent(r.parentOrderNo ?? "")}`);
    } catch (e) {
      if (challenge.handle(e)) {
        setNotice(t("challengeRequired"));
      } else {
        adopt(e);
      }
    } finally {
      setPaying(false);
    }
  };

  /** 零元单：不生成确认令牌、不带支付方式，提交后与卡支付进入同一结果页（订单推进是异步的，结果页轮询）。 */
  const placeOrder = async () => {
    if (!summary.payAmount) return;
    setPaying(true);
    setNotice(null);
    try {
      const r = await tradeApi.submit(sid, {
        expectVersion: page.version ?? 0,
        submitToken: bar.submitToken ?? "",
        expectedPayAmount: summary.payAmount,
        captchaToken: challenge.token,
        acceptedTermsVersions: terms.length > 0 ? terms : undefined,
      });
      challenge.reset();
      router.push(`/checkout/result?parent=${encodeURIComponent(r.parentOrderNo ?? "")}`);
    } catch (e) {
      if (challenge.handle(e)) {
        setNotice(t("challengeRequired"));
      } else {
        adopt(e);
      }
    } finally {
      setPaying(false);
    }
  };

  /** 微信支付、支付宝（买家在渠道侧付款）：提交后按下一步动作画二维码或整页跳到支付宝。 */
  const payInChannel = async (body: { methodType: string }) => {
    if (!summary.payAmount) return;
    // 手机微信内置浏览器还没有公众号 openid：先去静默授权，回来再付（cn-#68）
    if (authorizeWechatPayerFirst(optionsLoaded ? loadedOptions?.options : null, body)) return;
    setPaying(true);
    setNotice(null);
    try {
      track("add_payment_info", { currency: summary.payAmount.currency ?? "CNY", value: amount(summary.payAmount.amount), payment_type: body.methodType });
      const r = await tradeApi.submit(sid, {
        expectVersion: page.version ?? 0,
        submitToken: bar.submitToken ?? "",
        expectedPayAmount: summary.payAmount,
        paymentMethod: body,
        captchaToken: challenge.token,
        acceptedTermsVersions: terms.length > 0 ? terms : undefined,
      });
      challenge.reset();
      const redirect = redirectOf(r);
      if (redirect) {
        browser.go(redirect);
        return;
      }
      const jsapi = jsapiParamsOf(r);
      if (jsapi) {
        await invokeWechatJsapi(jsapi);
        router.push(`/checkout/result?parent=${encodeURIComponent(r.parentOrderNo ?? "")}`);
        return;
      }
      const codeUrl = qrCodeOf(r);
      if (codeUrl && r.parentOrderNo) {
        setWechatQr({ codeUrl, parent: r.parentOrderNo });
        // 刷新可恢复：地址换成重新支付页（review 2026-12-19 U-01）
        keepRepayUrl(r.parentOrderNo);
        return;
      }
      router.push(`/checkout/result?parent=${encodeURIComponent(r.parentOrderNo ?? "")}`);
    } catch (e) {
      if (challenge.handle(e)) {
        setNotice(t("challengeRequired"));
      } else {
        adopt(e);
      }
    } finally {
      setPaying(false);
    }
  };

  if (wechatQr) {
    return (
      <div className="mx-auto max-w-md">
        <WechatQrPanel
          codeUrl={wechatQr.codeUrl}
          parent={wechatQr.parent}
          amount={summary.payAmount}
          onDone={() => router.push(`/checkout/result?parent=${encodeURIComponent(wechatQr.parent)}`)}
        />
      </div>
    );
  }

  const pay = async () => {
    if (!payment.current || !summary.payAmount) return;
    setPaying(true);
    setNotice(null);
    try {
      // 已保存的卡不经 Payment Element 生成确认令牌（切片 P A28）
      const token = choice.savedMethodId ? { token: undefined } : await payment.current.createConfirmationToken();
      if (!choice.savedMethodId && !token.token) {
        setNotice(("error" in token && token.error) || t("checkPaymentDetails"));
        return;
      }
      // 支付路由不加载分析脚本：事件先入队，离开支付页后补发（lib/analytics）
      track("add_payment_info", { currency: summary.payAmount.currency ?? SITE_CURRENCY, value: amount(summary.payAmount.amount), payment_type: "CARD" });
      const r = await tradeApi.submit(sid, {
        expectVersion: page.version ?? 0,
        submitToken: bar.submitToken ?? "",
        expectedPayAmount: summary.payAmount,
        paymentMethod: paymentMethodBody(choice, token.token),
        captchaToken: challenge.token,
        acceptedTermsVersions: terms.length > 0 ? terms : undefined,
      });
      challenge.reset();
      // 银行验证失败或取消也进结果页（订单已创建，不能留在结算页重提），带标记让结果页立即提示（review 2026-12-19 U-02）
      let actionFailed = false;
      if (r.paymentStatus === "REQUIRES_ACTION" && r.nextActionClientSecret) {
        actionFailed = !!(await payment.current.handleNextAction(r.nextActionClientSecret)).error;
      }
      router.push(paymentResultHref(r.parentOrderNo ?? "", actionFailed));
    } catch (e) {
      if (challenge.handle(e)) {
        setNotice(t("challengeRequired"));
      } else {
        adopt(e);
      }
    } finally {
      setPaying(false);
    }
  };

  // 付款按钮带应付金额（“Pay $49.92”，主流做法：按下去之前再确认一次金额）；取不到金额时只显示 “Pay”
  const payLabel = summary.payAmount?.amount
    ? t("payAmount", { amount: formatMoney({ amount: summary.payAmount.amount, currency: summary.payAmount.currency ?? SITE_CURRENCY }, locale) })
    : t("pay");

  return (
    <div className="grid grid-cols-1 gap-6 lg:grid-cols-[minmax(0,1fr)_380px] lg:gap-8">
      <div className="space-y-6">
        {notice && (
          <p role="alert" className="vs-box p-3 text-sm">
            {notice}
          </p>
        )}
        {/* 缺地址的提示已在地址区与付款按钮旁显示，页首不再重复（cn-trial 走查 #10：同一句出现三次） */}
        <Messages messages={messagesFor(page, null).filter((m) => !(m.code === "ADDRESS_REQUIRED" && page.components?.["address"]))} />
        <FulfillModeSection component={page.components?.["fulfillMode"]} address={page.components?.["address"]} apply={apply} />
        {/* 自提不要收货地址 */}
        {!pickup && <AddressSection component={page.components?.["address"]} apply={apply} />}
        {groups.map((g, i) => (
          <GroupSection key={g.id} page={page} group={g} index={i + 1} total={groups.length} apply={apply} pickup={pickup} />
        ))}
        <CheckoutServices component={page.components?.["services"]} apply={apply} />
        <CouponSection component={page.components?.["coupon"]} apply={apply} />
        <PromoSection component={page.components?.["promoCode"]} apply={apply} />
        <GiftSection component={page.components?.["giftOptions"]} apply={apply} />
        <section aria-labelledby="payment-heading" className="space-y-3 vs-card p-4 md:p-6">
          <h2 id="payment-heading" className="text-lg font-bold">{t("payment")}</h2>
          {noPaymentNeeded ? (
            <p className="text-sm" data-testid="no-payment-needed">{t("noPaymentNeeded")}</p>
          ) : (
            <>
              {noCard && <CardMinimumNotice paypal={!!paypal} loaded={optionsLoaded} />}
              {!noCard && <MethodTabs value={method} onChange={setPayWith} available={available} />}
              {method === "WECHAT_PAY" && wechat && <WechatPayNote />}
              {method === "ALIPAY" && alipay && <AlipayNote />}
              {waitingOptions && <p role="status" className="text-sm text-ink-muted">{t("loadingPaymentOptions")}</p>}
              {!noCard && card && !waitingOptions && (
                <div className="space-y-4" hidden={(method === "PAYPAL" && !!paypal) || (method === "WECHAT_PAY" && wechat) || (method === "ALIPAY" && alipay)}>
                  <SavedPaymentPicker value={choice} onChange={setChoice} />
                  <div hidden={!!choice.savedMethodId}>
                    <PaymentForm ref={payment} amount={summary.payAmount?.amount ?? "0"} saveCard={choice.saveCard} />
                  </div>
                </div>
              )}
              {method === "PAYPAL" && paypal && (
                <p className="text-sm text-ink-muted">{t("youllApproveThePaymentWith")}</p>
              )}
            </>
          )}
        </section>
      </div>
      <aside aria-label={t("orderSummary")} className="h-fit space-y-4 vs-card p-5 md:p-6 lg:sticky lg:top-4">
        <h2 className="text-xl font-bold">{t("orderSummary")}</h2>
        <dl className="space-y-2 text-[15px]">
          <Row label={t("items")} value={summary.itemAmount} />
          {summary.orderPromo && summary.orderPromo.amount !== "0.00" && <Row label={t("promotions")} value={summary.orderPromo} negative />}
          {summary.coupon && summary.coupon.amount !== "0.00" && <Row label={t("coupons")} value={summary.coupon} negative />}
          {/* 还没选收货地址时运费与税算不出来：不显示 $0.00，避免买家以为免运费免税（验收 2026-12-17） */}
          {noAddress ? (
            <PendingRow label={t("shipping")} text={t("calculatedAfterAddress")} />
          ) : undeliverable ? (
            <PendingRow label={t("shipping")} text={t("notDeliverable")} />
          ) : (
            <Row label={t("shipping")} value={summary.freight} />
          )}
          {!noAddress && summary.shippingDiscount && summary.shippingDiscount.amount !== "0.00" && <Row label={t("shippingDiscount")} value={summary.shippingDiscount} negative />}
          {noAddress
            ? !taxInclusive && <PendingRow label={t("salesTax")} text={t("calculatedAfterAddress")} />
            : !(taxInclusive && isZeroAmount(summary.tax?.amount)) && <Row label={t("salesTax")} value={summary.tax} />}
          {!noAddress && summary.regulatoryFee && summary.regulatoryFee.amount !== "0.00" && <Row label={t("stateFees")} value={summary.regulatoryFee} />}
          <div className="flex items-baseline justify-between border-t border-line pt-3 text-lg font-bold">
            <dt>{noAddress ? t("totalBeforeShippingAndTax") : t("orderTotal")}</dt>
            <dd data-testid="pay-amount"><MoneyText value={summary.payAmount} /></dd>
          </div>
        </dl>
        {(bar.orderCount ?? 0) > 1 && <p className="text-xs text-ink-muted">{t("shipsInPackagesOnePayment", { orderCount: String(bar.orderCount ?? "") })}</p>}
        {priceChanged && <p className="text-sm font-medium">{t("reviewTheNewTotalThen")}</p>}
        {!bar.submittable && bar.blockReason && <p className="text-sm text-danger-600">{bar.blockReason}</p>}
        {/* 未配置 Stripe 可发布密钥（stripe-mock 阶段）时不能付款：按钮禁用，支付区显示“支付未配置” */}
        {challenge.widget}
        {terms.length > 0 && (
          <div className="space-y-1">
            <label className="flex items-start gap-2 text-sm">
              <input
                id="pickup-terms"
                type="checkbox"
                className="mt-1"
                checked={agreed}
                aria-invalid={askAgree && !agreed}
                aria-describedby={askAgree && !agreed ? "pickup-terms-ask" : undefined}
                onChange={(e) => setAgreed(e.target.checked)}
              />
              <span>{t("pickupTerms")}</span>
            </label>
            {askAgree && !agreed && <p id="pickup-terms-ask" role="alert" className="text-sm text-danger-600">{t("pickupTermsAsk")}</p>}
          </div>
        )}
        {noPaymentNeeded ? (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={() => agreedToPay() && void placeOrder()}
          >{t("placeOrder")}</Button>
        ) : method === "PAYPAL" && paypal ? (
          <PayPalButton
            config={paypal}
            disabled={!bar.submittable || termsMissing || paying || (challenge.required && !challenge.token)}
            createOrder={() => paypalApi.checkoutOrder(sid, bar.submitToken ?? "")}
            onApproved={payWithPayPal}
            onError={setNotice}
          />
        ) : (method === "WECHAT_PAY" && wechat) || (method === "ALIPAY" && alipay) ? (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={() => agreedToPay() && void payInChannel(method === "ALIPAY" ? alipayMethodBody() : wechatMethodBody())}
          >{payLabel}</Button>
        ) : noCard ? (
          // 卡不可用且 PayPal 未就绪（未配置或加载中）：不能付款，原因见支付区说明
          <Button className="h-13 w-full text-base" disabled>{payLabel}</Button>
        ) : (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || !publishableKey() || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={() => agreedToPay() && void pay()}
          >{payLabel}</Button>
        )}
        {/* 下单时的条款告知（设计变更 iteration-4 #147）：条款含仲裁约定，结算页与登录页都就近告知 */}
        <p className="text-xs text-ink-muted" data-testid="checkout-terms">{t.rich("byPlacingYourOrderYou", { link: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, link2: (chunks) => <a href="/policies/returns" className="underline">{chunks}</a>, link3: (chunks) => <a href="/policies/shipping" className="underline">{chunks}</a>, link4: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a>, link5: (chunks) => <a href={collectionNoticeHref(country)} className="underline">{chunks}</a> })}</p>
      </aside>
    </div>
  );
}

/** 尚未能计算的金额行（如未选地址时的运费、税）：显示说明文字而不是 $0.00。 */
function PendingRow({ label, text }: { label: string; text: string }) {
  return (
    <div className="flex justify-between gap-3">
      <dt>{label}</dt>
      <dd className="text-right text-sm text-ink-muted">{text}</dd>
    </div>
  );
}
