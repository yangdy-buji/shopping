"use client";

import Link from "next/link";
import { lineAttrText } from "@/lib/trade";
import { ApiError, errorMessage, formatMoney } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { amount, track } from "@/lib/analytics";
import { AddressForm, useEmptyAddress } from "@/components/account/address-form";
import { formatAddressWithName, isChinaAddress } from "@/lib/address";
import { accountApi, type AddressResponse } from "@/lib/account";
import { SITE_CURRENCY, cardUnavailable, children, data, findAction, isZeroAmount, messagesFor, toAction, tradeApi, type Action, type MoneyData, type PageComponent, type PageView, type PromoHintData, qualifyingItemsHref } from "@/lib/trade";
import { usePage } from "@/lib/use-page";
import { collectionNoticeHref } from "@/lib/legal";
import { useSiteCountry, useSiteParams } from "@/components/site/site-params";
import { NoteField } from "./cart-view";
import { CheckoutServices } from "@/components/services/services";
import { CouponSection } from "./coupon-section";
import { LineAttrEditor, type AttrChoice } from "./line-attr-editor";
import { Messages, MoneyText, QuantityStepper } from "./parts";
import { publishableKey } from "@/lib/stripe";
import { PaymentForm, type PaymentHandle } from "./payment-form";
import { NEW_CARD, paymentMethodBody, SavedPaymentPicker, type PaymentChoice } from "./saved-payment-methods";
import { paypalApi, paypalConfig, paypalMethodBody, type PaymentOption, type PayPalConfig } from "@/lib/paypal";
import { PayPalButton } from "./paypal-button";
import { CardMinimumNotice, MethodTabs, type PayWith } from "./method-tabs";
import { cardOffered, qrCodeOf, wechatMethodBody, wechatOffered, WechatPayNote, WechatQrPanel } from "./wechat-pay";
import { alipayMethodBody, alipayOffered, AlipayNote, browser, redirectOf } from "./alipay";
import { useLocale, useTranslations } from "next-intl";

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
  const [notice, setNotice] = useState<string | null>(null);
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
  // 微信支付（中国站 C3-1c）：路由给出时可选；没有卡时缺省选微信支付
  const wechat = optionsLoaded && wechatOffered(loadedOptions?.options);
  // 支付宝（C3-2）：路由给出时可选；没有卡也没有微信支付时缺省选支付宝
  const alipay = optionsLoaded && alipayOffered(loadedOptions?.options);
  const card = !(wechat || alipay) || cardOffered(optionsLoaded ? loadedOptions?.options : null);
  const method: PayWith = noCard ? "PAYPAL" : !card && payWith === "CARD" ? (wechat ? "WECHAT_PAY" : "ALIPAY") : payWith;
  const available: PayWith[] = [
    ...(card ? (["CARD"] as const) : []),
    ...(paypal ? (["PAYPAL"] as const) : []),
    ...(wechat ? (["WECHAT_PAY"] as const) : []),
    ...(alipay ? (["ALIPAY"] as const) : []),
  ];
  // 微信扫码（提交后服务端返回的 code_url 与父单号）
  const [wechatQr, setWechatQr] = useState<{ codeUrl: string; parent: string } | null>(null);

  useEffect(() => {
    if (!payAmount || isZeroAmount(payAmount)) return;
    let live = true;
    paypalApi.options(payAmount).then(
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
  }, [payAmount]);

  useEffect(() => {
    tradeApi.session(sid).then(setPage, (e) => {
      if (e instanceof ApiError && e.code === "CHECKOUT_SESSION_EXPIRED") {
        // 会话过期按来源回到入口：立即购买回首页、再次购买回订单列表、其余回购物车
        const source = e.details?.source;
        router.replace(source === "BUY_NOW" ? "/" : source === "REORDER" ? "/orders" : "/cart");
        return;
      }
      setError(e);
    });
  }, [sid, setPage, router]);

  if (error && !page) return <ErrorState error={error} />;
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
    return run((seq) => tradeApi.checkoutActions(sid, page.version ?? 0, seq, actions)).catch(adopt);
  };

  const summary = data<Summary>(page.components?.["summary"]);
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
      });
      challenge.reset();
      const redirect = redirectOf(r);
      if (redirect) {
        browser.go(redirect);
        return;
      }
      const codeUrl = qrCodeOf(r);
      if (codeUrl && r.parentOrderNo) {
        setWechatQr({ codeUrl, parent: r.parentOrderNo });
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
      });
      challenge.reset();
      if (r.paymentStatus === "REQUIRES_ACTION" && r.nextActionClientSecret) {
        await payment.current.handleNextAction(r.nextActionClientSecret);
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
        <Messages messages={messagesFor(page, null)} />
        <AddressSection component={page.components?.["address"]} apply={apply} />
        {groups.map((g, i) => (
          <GroupSection key={g.id} page={page} group={g} index={i + 1} total={groups.length} apply={apply} />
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
              {available.length > 1 && !noCard && <MethodTabs value={method} onChange={setPayWith} available={available} />}
              {method === "WECHAT_PAY" && wechat && <WechatPayNote />}
              {method === "ALIPAY" && alipay && <AlipayNote />}
              {!noCard && card && (
                <div hidden={(method === "PAYPAL" && !!paypal) || (method === "WECHAT_PAY" && wechat) || (method === "ALIPAY" && alipay)}>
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
          <Row label={t("shipping")} value={summary.freight} />
          {summary.shippingDiscount && summary.shippingDiscount.amount !== "0.00" && <Row label={t("shippingDiscount")} value={summary.shippingDiscount} negative />}
          {!(taxInclusive && isZeroAmount(summary.tax?.amount)) && <Row label={t("salesTax")} value={summary.tax} />}
          {summary.regulatoryFee && summary.regulatoryFee.amount !== "0.00" && <Row label={t("stateFees")} value={summary.regulatoryFee} />}
          <div className="flex items-baseline justify-between border-t border-line pt-3 text-lg font-bold">
            <dt>{t("orderTotal")}</dt>
            <dd data-testid="pay-amount"><MoneyText value={summary.payAmount} /></dd>
          </div>
        </dl>
        {(bar.orderCount ?? 0) > 1 && <p className="text-xs text-ink-muted">{t("shipsInPackagesOnePayment", { orderCount: String(bar.orderCount ?? "") })}</p>}
        {priceChanged && <p className="text-sm font-medium">{t("reviewTheNewTotalThen")}</p>}
        {!bar.submittable && bar.blockReason && <p className="text-sm text-danger-600">{bar.blockReason}</p>}
        {/* 未配置 Stripe 可发布密钥（stripe-mock 阶段）时不能付款：按钮禁用，支付区显示“支付未配置” */}
        {challenge.widget}
        {noPaymentNeeded ? (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={placeOrder}
          >{t("placeOrder")}</Button>
        ) : method === "PAYPAL" && paypal ? (
          <PayPalButton
            config={paypal}
            disabled={!bar.submittable || paying || (challenge.required && !challenge.token)}
            createOrder={() => paypalApi.checkoutOrder(sid, bar.submitToken ?? "")}
            onApproved={payWithPayPal}
            onError={setNotice}
          />
        ) : (method === "WECHAT_PAY" && wechat) || (method === "ALIPAY" && alipay) ? (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={() => payInChannel(method === "ALIPAY" ? alipayMethodBody() : wechatMethodBody())}
          >{payLabel}</Button>
        ) : noCard ? (
          // 卡不可用且 PayPal 未就绪（未配置或加载中）：不能付款，原因见支付区说明
          <Button className="h-13 w-full text-base" disabled>{payLabel}</Button>
        ) : (
          <Button
            className="h-13 w-full text-base"
            disabled={!bar.submittable || !publishableKey() || (challenge.required && !challenge.token)}
            loading={paying}
            onClick={pay}
          >{payLabel}</Button>
        )}
        {/* 下单时的条款告知（设计变更 iteration-4 #147）：条款含仲裁约定，结算页与登录页都就近告知 */}
        <p className="text-xs text-ink-muted" data-testid="checkout-terms">{t.rich("byPlacingYourOrderYou", { link: (chunks) => <a href="/policies/terms" className="underline">{chunks}</a>, link2: (chunks) => <a href="/policies/returns" className="underline">{chunks}</a>, link3: (chunks) => <a href="/policies/shipping" className="underline">{chunks}</a>, link4: (chunks) => <a href="/policies/privacy" className="underline">{chunks}</a>, link5: (chunks) => <a href={collectionNoticeHref(country)} className="underline">{chunks}</a> })}</p>
      </aside>
    </div>
  );
}

function Row({ label, value, negative = false }: { label: string; value?: MoneyData; negative?: boolean }) {
  return (
    <div className="flex justify-between">
      <dt>{label}</dt>
      <dd><MoneyText value={value} negative={negative} /></dd>
    </div>
  );
}

function AddressSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [adding, setAdding] = useState(false);
  const action = findAction(component, "SET_ADDRESS");
  const d = data<{ addressId?: string; shipTo?: { name?: string; line1?: string; line2?: string; city?: string; state?: string; zip?: string; country?: string; district?: string } }>(component);
  useEffect(() => {
    accountApi.addresses().then(setAddresses, () => setAddresses([]));
  }, []);
  return (
    <section aria-labelledby="address-heading" className="space-y-3 vs-card p-4 md:p-6">
      <h2 id="address-heading" className="text-lg font-bold">{t("shippingAddress")}</h2>
      {d.shipTo ? (
        <p className="text-[15px] font-medium leading-relaxed" data-testid="ship-to">
          {d.shipTo.country === "CN"
            ? formatAddressWithName({ ...d.shipTo, receiverName: d.shipTo.name, region: d.shipTo.state, postalCode: d.shipTo.zip })
            : `${d.shipTo.name}, ${d.shipTo.line1}, ${d.shipTo.city}, ${d.shipTo.state} ${d.shipTo.zip}`}
        </p>
      ) : (
        <p className="text-sm text-danger-600">{t("pleaseAddAShippingAddress")}</p>
      )}
      {/* 只有一个地址且已选中时不再重复显示下拉框（走查 2026-12-06：同一地址上下出现两遍） */}
      {action && addresses && addresses.length > 0 && !(addresses.length === 1 && String(addresses[0]?.id) === String(d.addressId ?? "")) && (
        <label className="block text-sm">
          <span className="font-medium text-ink-muted">{t("shipTo")}</span>
          <select
            className="mt-1 w-full vs-field"
            value={d.addressId ?? ""}
            onChange={(e) => apply([toAction(action, { addressId: e.target.value })])}
          >
            <option value="" disabled>{t("chooseAnAddress")}</option>
            {addresses.map((a) => (
              <option key={a.id} value={a.id}>
                {isChinaAddress(a.address) ? formatAddressWithName(a.address) : `${a.address?.receiverName}, ${a.address?.line1}, ${a.address?.city} ${a.address?.region}`}
              </option>
            ))}
          </select>
        </label>
      )}
      {adding ? (
        <NewAddress
          onCancel={() => setAdding(false)}
          onSaved={(a) => {
            setAddresses((prev) => [...(prev ?? []), a]);
            setAdding(false);
            if (action) apply([toAction(action, { addressId: a.id })]);
          }}
        />
      ) : (
        <Button variant="secondary" onClick={() => setAdding(true)}>{t("addANewAddress")}</Button>
      )}
    </section>
  );
}

/** 结算页新增地址：与地址簿同一校验流程（标准化建议 / 保持原样，变更 iteration-5 #735，UAT E12）。 */
function NewAddress({ onSaved, onCancel }: { onSaved: (a: AddressResponse) => void; onCancel: () => void }) {
  const t = useTranslations("trade.checkoutView");
  const empty = useEmptyAddress();
  return (
    <AddressForm
      initial={empty}
      ariaLabel={t("addANewAddress")}
      onSave={async (address, verified) => onSaved(await accountApi.createAddress(address, verified, false))}
      onCancel={onCancel}
    />
  );
}

function GroupSection({
  page,
  group,
  index,
  total,
  apply,
}: {
  page: PageView;
  group: PageComponent;
  index: number;
  total: number;
  apply: (a: Action[]) => Promise<unknown>;
}) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{
    shopName?: string;
    warehouseDisplayName?: string;
    deliveryBy?: string;
    groupKey: string;
    promotionHints?: PromoHintData[];
  }>(group);
  // 包邮凑单提示（CONFIRM 才算运费优惠，文案已按页面语言解析，变更 iteration-5 #544）
  const hints = (d.promotionHints ?? []).filter((h) => h.text);
  const items = children(page, group.id ?? "");
  const lines = items.filter((c) => c.type === "line");
  const shipping = items.find((c) => c.type === "shipping");
  const note = items.find((c) => c.id?.startsWith("note:"));
  return (
    <section className="space-y-3 vs-card p-4 md:p-6" aria-label={t("shipmentOf", { index: String(index), total: String(total) })}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 className="text-lg font-bold">
          {total > 1 ? t("shipmentOf", { index: String(index), total: String(total) }) : t("items")} · {d.shopName ?? t("storeName")}
        </h2>
        <span className="text-sm text-ink-muted">
          {d.deliveryBy === "SELLER" ? t("shippedBySeller") : t("shippedByVsMall")}
          {d.warehouseDisplayName ? ` · ${d.warehouseDisplayName}` : ""}
        </span>
      </div>
      {hints.map((h) => (
        <p key={h.text} className="rounded-[var(--radius-control)] bg-brand-50 px-4 py-2.5 text-sm font-medium" data-testid="shipping-hint">
          {h.text}{" "}
          {/* 有活动 id 时直达活动商品（变更 iteration-5 #760），旧报价没有 id 时回购物车 */}
          <Link className="text-brand-600 underline" href={qualifyingItemsHref(h) ?? "/cart"}>
            {qualifyingItemsHref(h) ? t("shopQualifyingItems") : t("addItems")}
          </Link>
        </p>
      ))}
      {lines.map((l) => (
        <CheckoutLine key={l.id} page={page} line={l} apply={apply} />
      ))}
      {shipping && <ShippingChoice component={shipping} apply={apply} />}
      {note && findAction(note, "SET_FIELD") && (
        <NoteField label={t("deliveryNote")} initial="" onSave={(value) => apply([toAction(findAction(note, "SET_FIELD")!, { value })])} />
      )}
    </section>
  );
}

function CheckoutLine({ page, line, apply }: { page: PageView; line: PageComponent; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{ lineKey: string; title?: string; image?: string; saleAttrs?: string[]; extAttrs?: Record<string, string>; attrOptions?: AttrChoice[]; unresolvedAttrs?: string[]; quantity: string; unitPrice?: MoneyData; itemAmount?: MoneyData; payAmount?: MoneyData; maxPurchasable?: string; returnable?: boolean }>(line);
  const qty = findAction(line, "CHANGE_QTY");
  const remove = findAction(line, "REMOVE_LINE");
  const attrs = findAction(line, "CHANGE_LINE_ATTRS");
  return (
    <div className="flex gap-3 border-t border-line pt-4 md:gap-4">
      {/* 商品图来自对象存储，尺寸固定，不经 next/image */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      {d.image && <img src={d.image} alt="" width={80} height={80} className="h-20 w-20 shrink-0 rounded-[var(--radius-control)] bg-line object-cover" />}
      <div className="min-w-0 flex-1 space-y-1">
        <p className="font-medium">{d.title}</p>
        {d.saleAttrs && d.saleAttrs.length > 0 && <p className="text-sm text-ink-muted">{d.saleAttrs.join(" · ")}</p>}
        {lineAttrText(d.extAttrs) && <p className="text-sm text-ink-muted">{lineAttrText(d.extAttrs)}</p>}
        {/* 商品不支持无理由退货时在结算页明示（中国站“不支持七天无理由”，C4-2c，cn-#45） */}
        {d.returnable === false && (
          <p className="text-sm font-medium text-ink" data-testid="line-not-returnable">
            {t("notReturnable")}
          </p>
        )}
        <p className="text-sm">
          {t.rich("each", { moneyText: () => <MoneyText value={d.unitPrice} /> })}</p>
        {attrs && (
          <LineAttrEditor
            key={JSON.stringify(d.extAttrs ?? {})}
            title={d.title}
            options={d.attrOptions}
            values={d.extAttrs}
            unresolved={d.unresolvedAttrs}
            onSave={(extAttrs) => apply([toAction(attrs, { extAttrs })])}
          />
        )}
        <Messages messages={messagesFor(page, line.id ?? "")} />
        <div className="flex items-center gap-3">
          {qty && (
            <QuantityStepper
              label={t("quantityFor", { title: d.title ?? "" })}
              value={Number.parseInt(d.quantity, 10)}
              max={d.maxPurchasable ? Number.parseInt(d.maxPurchasable, 10) : undefined}
              onChange={(n) => apply([toAction(qty, { quantity: String(n) })])}
            />
          )}
          {remove && (
            <Button variant="ghost" disabled={!remove.enabled} title={remove.disabledReason} onClick={() => apply([toAction(remove)])}>{t("remove")}</Button>
          )}
        </div>
      </div>
      {/* 行展示税前金额（单价 × 数量）；运费、优惠、税在订单摘要（变更 iteration-5 #698） */}
      <p className="shrink-0 text-base font-bold"><MoneyText value={d.itemAmount ?? d.payAmount} /></p>
    </div>
  );
}

/** 业务日（yyyy-MM-dd）显示成 “Fri, Dec 11”；按 UTC 解析，避免浏览器时区把日期挪一天。解析不了时原样返回。 */
export function shortDate(day: string, locale: string): string {
  const [y, m, dd] = day.split("-").map(Number);
  if (!y || !m || !dd) return day;
  const d = new Date(Date.UTC(y, m - 1, dd));
  return d.toLocaleDateString(locale, { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" });
}

function ShippingChoice({ component, apply }: { component: PageComponent; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{ options?: string[]; method?: string; freight?: MoneyData; estimate?: { earliest: string; latest: string } }>(component);
  const action = findAction(component, "SET_SHIPPING");
  const locale = useLocale();
  return (
    <fieldset className="space-y-2 text-sm">
      <legend className="pb-1 text-[15px] font-semibold">{t("shippingMethod")}</legend>
      {/* 每种配送方式一张可点的卡片；选中的那张显示运费与预计送达（后端只给当前所选方式的运费与时效） */}
      <div className="grid gap-2 sm:grid-cols-2">
        {(d.options ?? []).map((o) => {
          const selected = d.method === o;
          return (
            <label
              key={o}
              className={`flex cursor-pointer items-start gap-3 rounded-[var(--radius-control)] border p-3.5 ${selected ? "border-brand-600 bg-brand-50" : "border-line-strong bg-surface hover:border-ink-muted"}`}
            >
              <input
                type="radio"
                className="mt-0.5"
                name={component.id}
                checked={selected}
                disabled={!action}
                onChange={() => action && apply([toAction(action, { method: o })])}
              />
              <span className="min-w-0 flex-1">
                <span className="block text-[15px] font-semibold">{o === "EXPEDITED" ? t("expedited") : t("standard")}</span>
                {selected && d.estimate && (
                  <span className="block text-ink-muted">{t("arrives", { earliest: shortDate(d.estimate.earliest, locale), latest: shortDate(d.estimate.latest, locale) })}</span>
                )}
              </span>
              {selected && <span className="shrink-0 font-bold"><MoneyText value={d.freight} /></span>}
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}

function PromoSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [code, setCode] = useState("");
  const applyAction = findAction(component, "APPLY_PROMO_CODE");
  const d = data<{ codes?: { code: string; valid: boolean; message?: string }[] }>(component);
  if (!component) return null;
  return (
    <section aria-labelledby="promo-heading" className="space-y-2 vs-card p-4 md:p-6">
      <h2 id="promo-heading" className="text-lg font-bold">{t("promoCode")}</h2>
      <div className="flex gap-2">
        <input
          aria-label={t("promoCode")}
          className="flex-1 vs-field"
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />
        <Button
          variant="secondary"
          disabled={!applyAction || code.trim() === ""}
          onClick={() => applyAction && apply([toAction(applyAction, { code: code.trim() })]).then(() => setCode(""))}
        >{t("apply")}</Button>
      </div>
      {(d.codes ?? []).map((c) => {
        const remove = component.actions?.find((a) => a.type === "REMOVE_PROMO_CODE" && a.fixedParams?.code === c.code);
        return (
          <p key={c.code} className="flex items-center gap-2 text-sm">
            <span className="font-mono">{c.code}</span>
            <span className={c.valid ? "text-success-700" : "text-danger-600"}>{c.message}</span>
            {remove && (
              <Button variant="ghost" onClick={() => apply([toAction(remove)])}>{t("remove")}</Button>
            )}
          </p>
        );
      })}
    </section>
  );
}

function GiftSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [gift, setGift] = useState(false);
  const flag = component?.actions?.find((a) => a.fixedParams?.path === "orderAttrs.plat.gift_order");
  const message = component?.actions?.find((a) => a.fixedParams?.path === "orderAttrs.plat.gift_message");
  if (!component || !flag) return null;
  return (
    <section className="space-y-2 vs-card p-4 md:p-6">
      <label className="flex cursor-pointer items-center gap-3 text-[15px]">
        <input
          type="checkbox"
          checked={gift}
          onChange={(e) => {
            setGift(e.target.checked);
            apply([toAction(flag, { value: e.target.checked ? "true" : "" })]);
          }}
        />{t("thisOrderIsAGift")}</label>
      {gift && message && <NoteField label={t("giftMessage")} initial="" onSave={(value) => apply([toAction(message, { value })])} />}
    </section>
  );
}
