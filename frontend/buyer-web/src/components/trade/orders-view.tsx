"use client";

import { serviceStatusText } from "@/lib/services";
import { useSiteCountry, useSiteParams } from "@/components/site/site-params";
import { InvoicePanel } from "./invoices";
import { errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { OrderVirtualSection } from "@/components/vouchers/vouchers";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { cancelLabel, isInstantCancel } from "@/lib/aftersale";
import { SITE_CURRENCY, appendOrderPage, cardUnavailable, groupByParent, hasMoreOrders, isZeroAmount, lineAttrText, statusText, tradeApi, type BuyerActionCode, type OrderDetail, type OrderPage } from "@/lib/trade";
import { ShipmentTracking } from "./tracking-view";
import { AddressChangePanel } from "./address-change";
import { MoneyText } from "./parts";
import { PaymentForm, type PaymentHandle } from "./payment-form";
import { NEW_CARD, paymentMethodBody, SavedPaymentPicker, type PaymentChoice } from "./saved-payment-methods";
import { paypalApi, paypalConfig, paypalMethodBody, type PaymentOption, type PayPalConfig } from "@/lib/paypal";
import { PayPalButton } from "./paypal-button";
import { CardMinimumNotice, MethodTabs, type PayWith } from "./method-tabs";
import { cardOffered, qrCodeOf, wechatMethodBody, wechatOffered, WechatPayNote, WechatQrPanel } from "./wechat-pay";
import { alipayMethodBody, alipayOffered, AlipayNote, browser, redirectOf } from "./alipay";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";
import { codeText } from "@/i18n/types";

/** 订单列表页签（交易 BuyerOrderTab）。 */
const TABS = ["ALL", "WAIT_PAY", "WAIT_SHIP", "SHIPPED", "COMPLETED", "AFTERSALE"] as const;
type OrderTab = (typeof TABS)[number];
/* 页签文案在 trade.ordersView.tabs.{码}；付款后取消的提示（冷静期外为“申请取消”，结果以是否已发货为准）与取消失败兜底文案
 * 在 cancelRequested / cancelFailed，详情页两处取消共用。 */

/**
 * 订单列表（买家端 #10）：一次付款（父单）展示为一张订单卡片，卡片内按子单列出商品与各自状态；卡片状态取进度最靠前的子单；
 * 可执行操作原样来自后端（OrderActionPolicy）。
 */
export function OrdersView() {
  const tt = useTranslations("lib.trade");
  const tr = useTranslations("trade.ordersView");
  const [tab, setTab] = useState<OrderTab>("ALL");
  const [page, setPage] = useState<OrderPage | null>(null);
  const [error, setError] = useState<unknown>(null);
  // 加载更多（全局 review H11）：page 里累积已加载的各页；切换页签回到第一页
  const [loadingMore, setLoadingMore] = useState(false);
  const [moreError, setMoreError] = useState<unknown>(null);
  const [exhausted, setExhausted] = useState(false);
  const currentTab = useRef(tab);

  useEffect(() => {
    currentTab.current = tab;
    // 快速切换页签时丢弃旧页签晚到的响应，避免覆盖当前页签
    let stale = false;
    tradeApi.orders(tab).then(
      (p) => !stale && setPage(p),
      (e) => !stale && setError(e),
    );
    return () => {
      stale = true;
    };
  }, [tab]);

  const loadMore = async () => {
    if (!page || loadingMore) return;
    const forTab = tab;
    setLoadingMore(true);
    setMoreError(null);
    try {
      const next = await tradeApi.orders(forTab, (page.page ?? 1) + 1);
      if (currentTab.current !== forTab) return; // 加载期间切了页签：丢弃
      setExhausted((next.items ?? []).length === 0);
      setPage((loaded) => (loaded ? appendOrderPage(loaded, next) : next));
    } catch (e) {
      // 已加载的订单保留，只在按钮旁提示，可再点一次重试
      if (currentTab.current === forTab) setMoreError(e);
    } finally {
      setLoadingMore(false);
    }
  };

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{tr("yourOrders")}</h1>
      <div role="tablist" className="flex flex-wrap gap-2">
        {TABS.map((code) => (
          <button
            key={code}
            role="tab"
            id={`orders-tab-${code}`}
            aria-controls="orders-panel"
            aria-selected={tab === code}
            className={tab === code ? "rounded border-b-2 border-brand-600 px-3 py-1 font-medium" : "px-3 py-1"}
            onClick={() => {
              setPage(null);
              setError(null); // 上一个页签加载失败后切换页签要能重新加载
              setMoreError(null);
              setExhausted(false);
              setTab(code);
            }}
          >
            {tr(`tabs.${code}`)}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="orders-panel" aria-labelledby={`orders-tab-${tab}`}>
        {error ? (
          <ErrorState error={error} />
        ) : !page ? (
          <PageSkeleton />
        ) : (page.items ?? []).length === 0 ? (
          <EmptyState title={tr("noOrdersYet")} action={{ label: tr("startShopping"), href: "/" }} />
        ) : (
          <>
          <ul className="space-y-4">
            {groupByParent(page.items ?? []).map((g) => (
              <li key={g.parentOrderNo} className="vs-card p-4" data-testid={`order-${g.parentOrderNo}`}>
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <p className="font-semibold">{statusText(g.status, tt)}</p>
                  <p className="text-sm text-ink-muted">{tr("order", { parentOrderNo: g.parentOrderNo })}</p>
                </div>
                {g.cards.map((c) => (
                  <div key={c.orderNo} className="mt-3 border-t border-line pt-3">
                    {g.cards.length > 1 && <p className="text-sm text-ink-muted">{c.statusText}</p>}
                    <ul className="text-sm">
                      {(c.lines ?? []).map((l) => (
                        <li key={l.itemId}>
                          {l.title} × {l.quantity}
                        </li>
                      ))}
                    </ul>
                    <div className="mt-2 flex items-center justify-between">
                      <MoneyText value={c.payAmount} />
                      <a className="text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(c.orderNo ?? "")}`}>{tr("viewDetails")}</a>
                    </div>
                  </div>
                ))}
                {g.status === "WAIT_PAY" && (
                  <Button asChild className="mt-3">
                    <a href={`/pay?parent=${encodeURIComponent(g.parentOrderNo)}`}>{tr("payNow")}</a>
                  </Button>
                )}
              </li>
            ))}
          </ul>
          {hasMoreOrders(page, exhausted) && (
            <div className="mt-4 space-y-2">
              {moreError ? <p role="alert" className="text-sm text-danger-600">{errorMessage(moreError, tr("showMoreFailed"))}</p> : null}
              <Button variant="secondary" loading={loadingMore} onClick={loadMore}>{tr("showMoreOrders")}</Button>
            </div>
          )}
          </>
        )}
      </div>
    </div>
  );
}

/** 订单详情（买家端 #11）：状态时间线、收货地址、商品、价格明细、支付方式；去支付、取消（只在后端给出可执行时显示）。 */
/**
 * 确认收货（中国站，C4-2c，cn-#45）：先问一次再提交（与国内主流一致，确认后订单完成、开始算售后期）；
 * 动作的 deadline 是自动确认时间，按钮下提示。
 */
function ConfirmReceipt({ deadline, onConfirm }: { deadline?: string; onConfirm: () => Promise<void> }) {
  const tr = useTranslations("trade.ordersView");
  const locale = useLocale();
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);
  const auto = deadline
    ? tr("autoConfirmAt", {
        time: formatDateTime(deadline, locale, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" }),
      })
    : null;
  if (!asking) {
    return (
      <div className="flex flex-col gap-1">
        <Button onClick={() => setAsking(true)}>{tr("confirmReceipt")}</Button>
        {auto && (
          <p className="text-xs text-ink-muted" data-testid="auto-confirm">
            {auto}
          </p>
        )}
      </div>
    );
  }
  const confirm = async () => {
    setBusy(true);
    try {
      await onConfirm();
    } finally {
      setBusy(false);
      setAsking(false);
    }
  };
  return (
    <div
      role="group"
      aria-label={tr("confirmReceipt")}
      className="flex flex-col gap-2 vs-box p-3"
      data-testid="confirm-receipt-ask"
    >
      <p className="text-sm">{tr("confirmReceiptQuestion")}</p>
      <div className="flex gap-2">
        <Button disabled={busy} onClick={confirm}>
          {tr("confirmReceiptYes")}
        </Button>
        <Button variant="ghost" disabled={busy} onClick={() => setAsking(false)}>
          {tr("notYet")}
        </Button>
      </div>
    </div>
  );
}

/**
 * 取消订单二次确认（变更 iteration-5 #838）：取消不可撤销，先问一句再调接口；与确认收货同一种就地确认，不弹窗。
 */
function ConfirmCancel({ label, question, onConfirm }: { label: string; question: string; onConfirm: () => Promise<void> }) {
  const tr = useTranslations("trade.ordersView");
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);
  if (!asking) {
    return (
      <Button variant="secondary" onClick={() => setAsking(true)}>
        {label}
      </Button>
    );
  }
  const confirm = async () => {
    setBusy(true);
    try {
      await onConfirm();
    } finally {
      setBusy(false);
      setAsking(false);
    }
  };
  return (
    <div role="group" aria-label={label} className="flex flex-col gap-2 vs-box p-3" data-testid="confirm-cancel-ask">
      <p className="text-sm">{question}</p>
      <div className="flex gap-2">
        <Button variant="secondary" loading={busy} disabled={busy} onClick={confirm}>
          {tr("cancelYes")}
        </Button>
        <Button variant="ghost" disabled={busy} onClick={() => setAsking(false)}>
          {tr("keepOrder")}
        </Button>
      </div>
    </div>
  );
}

export function OrderDetailView({ orderNo }: { orderNo: string }) {
  const { taxInclusive } = useSiteParams();
  const ta = useTranslations("lib.aftersale");
  const tsv = useTranslations("lib.services");
  const tg = useTranslations("common");
  const tr = useTranslations("trade.ordersView");
  const locale = useLocale();
  const [order, setOrder] = useState<OrderDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [changingAddress, setChangingAddress] = useState(false);
  const router = useRouter();
  // 电子发票只在中国站（cn-#45）
  const chinaSite = useSiteCountry() === "CN";

  /** 重新取详情；返回取到的订单（失败为 null），取消后按实际状态选提示。 */
  const load = () =>
    tradeApi.order(orderNo).then(
      (o) => {
        setOrder(o);
        return o;
      },
      (e) => {
        setError(e);
        return null;
      },
    );
  useEffect(() => {
    tradeApi.order(orderNo).then(setOrder, setError);
  }, [orderNo]);

  if (error) return <ErrorState error={error} />;
  if (!order) return <PageSkeleton />;

  const action = (code: BuyerActionCode) => order.actions?.find((a) => a.code === code);
  const pay = action("PAY");
  const cancel = action("CANCEL");
  const cancelAfterPay = action("CANCEL_AFTER_PAY");
  const modifyAddress = action("MODIFY_ADDRESS");
  const rebuy = action("REBUY");
  const confirmReceipt = action("CONFIRM_RECEIPT");
  const receipt = action("DOWNLOAD_RECEIPT");
  const p = order.price;
  const delivered = order.status === "SHIPPED" || order.status === "COMPLETED";
  // 零元单（应付为 0）取消 / 退货没有退回的钱：行上写 “canceled / returned”，不写 “refunded”（变更 iteration-5 #783）
  const zeroPay = p?.payAmount?.amount !== undefined && Number(p.payAmount.amount) === 0;
  const refundedQtyKey = !zeroPay ? "refundedQty" : order.status === "CLOSED" ? "canceledQty" : "returnedQty";
  // 服务券 / 数字凭证（迭代 5 切片 5A）：没有物流，展示券与凭证；退款按次 / 按份
  const viewCode = action("VIEW_CODE");

  const doCancel = async (paid: boolean) => {
    try {
      await tradeApi.cancel(orderNo);
      await load();
      setNotice(
        paid
          ? tr("cancelRequested")
          : tr("orderCanceled"),
      );
    } catch (e) {
      setNotice(errorMessage(e, tr("cancelFailed")));
    }
  };

  /** 确认收货（中国站）：成功后用返回的详情刷新。 */
  const doConfirmReceipt = async () => {
    try {
      setOrder(await tradeApi.confirmReceipt(orderNo));
      setNotice(tr("receiptConfirmed"));
    } catch (e) {
      setNotice(errorMessage(e, tr("confirmReceiptFailed")));
    }
  };

  /** 再次购买：加入购物车后提示；有未能加入的商品时列出标题。 */
  const doRebuy = async () => {
    try {
      const r = await tradeApi.rebuy(orderNo);
      const skipped = r.unavailableTitles ?? [];
      setNotice(
        (r.added ?? 0) > 0
          ? tr("rebuyAdded", { count: r.added ?? 0 }) + (skipped.length > 0 ? tr("rebuySkipped", { titles: skipped.join(", ") }) : "")
          : tr("rebuyNone"),
      );
      if ((r.added ?? 0) > 0) router.push("/cart");
    } catch (e) {
      setNotice(errorMessage(e, tg("genericError")));
    }
  };

  const doCancelAfterPay = async () => {
    const deadline = cancelAfterPay?.deadline;
    try {
      await tradeApi.cancel(orderNo);
      const after = await load();
      // 冷静期内即时取消：刷新后已是 CLOSED 时用完成时态（staging 走查 B13-1）；零元单没有退款，不提退款（变更 iteration-5 #783）
      setNotice(
        after?.status === "CLOSED"
          ? zeroPay
            ? tr("orderCanceled")
            : tr("canceledWithRefund")
          : !deadline
            ? tr("cancelRequested")
            : isInstantCancel(deadline)
              ? tr("cancelingWithRefund")
              : tr("stoppingShipment"),
      );
    } catch (e) {
      setNotice(errorMessage(e, tr("cancelFailed")));
    }
  };

  return (
    <div className="space-y-6">
      <div>
        {/* 承运商退回途中不再显示 “Shipped”（变更 iteration-5 #746） */}
        <h1 className="text-2xl font-semibold">{order.returningToSender ? tr("returningToSender") : order.statusText}</h1>
        <p className="text-sm text-ink-muted">{tr("order", { parentOrderNo: order.parentOrderNo ?? "" })}</p>
        {/* 进行中的取消 / 退款（后端判定，变更 iteration-5 #743）优先于副标题 */}
        {order.progress ? (
          <p className="text-sm font-medium" data-testid="order-progress">{codeText(tr, "progress", order.progress, order.subText)}</p>
        ) : (
          order.subText && <p className="text-sm">{order.subText}</p>
        )}
      </div>
      {notice && <p role="status" className="text-sm">{notice}</p>}
      <ol className="flex flex-wrap gap-4 text-sm" aria-label={tr("orderTimeline")}>
        {(order.timeline ?? []).map((t) => (
          <li key={t.label}>
            <span className="font-medium">{t.label}</span>{" "}
            <time dateTime={t.at}>{formatDateTime(t.at, locale)}</time>
          </li>
        ))}
      </ol>
      {order.receiver && (
        <section aria-label={tr("shippingAddress")} className="text-sm">
          <h2 className="font-semibold">{tr("shipTo")}</h2>
          <p>
            {order.receiver.name}, {order.receiver.line1}, {order.receiver.city}, {order.receiver.state} {order.receiver.zip}
          </p>
        </section>
      )}
      {viewCode ? <OrderVirtualSection orderNo={orderNo} /> : <ShipmentTracking orderNo={orderNo} />}
      <section aria-label={tr("items")} className="space-y-2">
        {(order.lines ?? []).map((l) => (
          <div key={l.itemId} className="flex justify-between border-t border-line pt-2 text-sm">
            <span>
              {l.title}
              {l.saleAttrs && l.saleAttrs.length > 0 ? ` (${l.saleAttrs.join(" · ")})` : ""} × {l.quantity}
              {l.itemType === "GIFT" ? tr("freeGift") : ""}
              {lineAttrText(l.extAttrs) && <span className="block text-ink-muted">{lineAttrText(l.extAttrs)}</span>}
              {/* 行上已退件数（变更 iteration-5 #742） */}
              {Number(l.refundedQuantity ?? "0") > 0 && (
                <span className="block text-ink-muted" data-testid="line-refunded">{tr(refundedQtyKey, { count: l.refundedQuantity ?? "" })}</span>
              )}
              {l.service ? (
                <span className="block text-ink-muted" data-testid="service-line">
                  {serviceStatusText(l.service.status, tsv)}
                  {l.service.appointmentText ? ` · ${l.service.appointmentText}` : ""}
                </span>
              ) : null}
            </span>
            <span className="flex items-center gap-3">
              {l.service?.workOrderNo && (
                <a className="text-brand-600 underline" href={`/account/services/${encodeURIComponent(l.service.workOrderNo)}`}>
                  {order.actions?.some((a) => a.code === `BOOK_SERVICE:${l.itemId}`)
                    ? tr("bookATime")
                    : order.actions?.some((a) => a.code === `RESCHEDULE_SERVICE:${l.itemId}`)
                      ? tr("changeTime")
                      : tr("viewService")}
                </a>
              )}
              {delivered && l.itemType !== "GIFT" && l.itemType !== "SERVICE" && (
                <a
                  className="text-brand-600 underline"
                  href={`/orders/${encodeURIComponent(orderNo)}/return?item=${encodeURIComponent(l.itemId ?? "")}`}
                >
                  {viewCode ? tr("requestARefund") : tr("returnOrRefund")}
                </a>
              )}
              {/* 行展示税前金额（单价 × 数量），各行相加等于下方 Items；优惠与税只在价格明细里（变更 iteration-5 #698） */}
              <MoneyText value={l.itemAmount ?? l.payAmount} />
            </span>
          </div>
        ))}
      </section>
      {p && (
        <dl className="max-w-sm space-y-1 text-sm" aria-label={tr("priceDetails")}>
          <div className="flex justify-between"><dt>{tr("items")}</dt><dd><MoneyText value={p.itemAmount} /></dd></div>
          {/* 优惠逐项展示（与结算页一致），否则明细加不出合计（变更 iteration-5 #697） */}
          {p.orderPromo && p.orderPromo.amount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("promotions")}</dt><dd><MoneyText value={p.orderPromo} negative /></dd></div>
          )}
          {p.coupon && p.coupon.amount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("coupons")}</dt><dd><MoneyText value={p.coupon} negative /></dd></div>
          )}
          <div className="flex justify-between"><dt>{tr("shipping")}</dt><dd><MoneyText value={p.freight} /></dd></div>
          {p.shippingDiscount && p.shippingDiscount.amount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("shippingDiscount")}</dt><dd><MoneyText value={p.shippingDiscount} negative /></dd></div>
          )}
          {!(taxInclusive && isZeroAmount(p.tax?.amount)) && (
            <div className="flex justify-between"><dt>{tr("salesTax")}</dt><dd><MoneyText value={p.tax} /></dd></div>
          )}
          {p.regulatoryFee && p.regulatoryFee.amount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("stateFees")}</dt><dd><MoneyText value={p.regulatoryFee} /></dd></div>
          )}
          <div className="flex justify-between font-semibold"><dt>{tr("total")}</dt><dd><MoneyText value={p.payAmount} /></dd></div>
          {/* 已退金额由后端给出（退款账本合计，变更 iteration-5 #742） */}
          {order.refundedAmount && order.refundedAmount.amount !== "0.00" && (
            <div className="flex justify-between" data-testid="order-refunded"><dt>{tr("refunded")}</dt><dd><MoneyText value={order.refundedAmount} negative /></dd></div>
          )}
          {/* dl 里只能有 dt / dd（或包住它们的 div），付款方式也写成一组（axe definition-list） */}
          {order.paymentMethodBrief && (
            <div className="flex justify-between text-ink-muted"><dt>{tr("paidWith")}</dt><dd>{order.paymentMethodBrief}</dd></div>
          )}
        </dl>
      )}
      <div className="flex flex-wrap gap-3">
        {pay?.enabled && (
          <Button onClick={() => router.push(`/pay?parent=${encodeURIComponent(order.parentOrderNo ?? "")}`)}>{tr("payNow")}</Button>
        )}
        {cancel?.enabled && (
          <ConfirmCancel label={tr("cancelOrder")} question={tr("cancelQuestion")} onConfirm={() => doCancel(false)} />
        )}
        <Button asChild variant="ghost">
          <a href={`/account/cases/new?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>{tr("contactCustomerService")}</a>
        </Button>
        <Button asChild variant="ghost">
          <a href={`/account/cases/complaint?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>{tr("fileAComplaint")}</a>
        </Button>
        {cancelAfterPay?.enabled && (
          <ConfirmCancel
            label={cancelLabel(cancelAfterPay.deadline, ta)}
            question={zeroPay ? tr("cancelQuestion") : tr("cancelPaidQuestion")}
            onConfirm={doCancelAfterPay}
          />
        )}
        {confirmReceipt?.enabled && <ConfirmReceipt deadline={confirmReceipt.deadline} onConfirm={doConfirmReceipt} />}
        {rebuy?.enabled && (
          <Button variant="secondary" onClick={doRebuy}>{tr("buyItAgain")}</Button>
        )}
        {receipt?.enabled && order.parentOrderNo && (
          <Button asChild variant="ghost">
            <a href={`/orders/receipt/${encodeURIComponent(order.parentOrderNo)}`}>{tr("viewReceipt")}</a>
          </Button>
        )}
        {modifyAddress?.enabled && !changingAddress && (
          <Button variant="secondary" onClick={() => setChangingAddress(true)}>{tr("changeAddress")}</Button>
        )}
        {cancelAfterPay && !cancelAfterPay.enabled && cancelAfterPay.reason && (
          <p className="text-sm text-ink-muted">{cancelAfterPay.reason}</p>
        )}
        {delivered && !viewCode && (
          <a className="self-center text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(orderNo)}/not-received`}>{tr("didntGetYourPackage")}</a>
        )}
        <Link className="self-center text-sm text-brand-600 underline" href="/returns">{tr("returnsRefunds")}</Link>
      </div>
      {modifyAddress && !modifyAddress.enabled && modifyAddress.reason && (
        <p className="text-sm text-ink-muted">{modifyAddress.reason}</p>
      )}
      {changingAddress && (
        <AddressChangePanel
          parentOrderNo={order.parentOrderNo ?? ""}
          onClose={() => setChangingAddress(false)}
          onLimitReached={() => void load()}
          onDone={async (message) => {
            setChangingAddress(false);
            setNotice(message);
            await load();
          }}
        />
      )}
      {chinaSite && <InvoicePanel orderNo={order.orderNo ?? orderNo} orderStatus={order.status} />}
    </div>
  );
}

/** 重新支付（待付款订单“去支付”）：不延长付款时限；支付方式先收集再确认。 */
export function RepayView({ parent }: { parent: string }) {
  const tr = useTranslations("trade.ordersView");
  const [amount, setAmount] = useState<string | null>(null);
  // 应付币种以后端为准；没给时用本站币种（中国站人民币），不写死美元
  const [currency, setCurrency] = useState<string>(SITE_CURRENCY);
  const [error, setError] = useState<unknown>(null);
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
  const [wechatQr, setWechatQr] = useState<string | null>(null);

  useEffect(() => {
    if (!amount || isZeroAmount(amount)) return;
    let live = true;
    paypalApi.options(amount).then(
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
  }, [amount]);

  useEffect(() => {
    tradeApi.paymentResult(parent).then((r) => {
      if (r.status === "SUCCEEDED" || r.status === "CLOSED") {
        router.replace(`/checkout/result?parent=${encodeURIComponent(parent)}`);
        return;
      }
      setAmount(r.payAmount?.amount ?? "0");
      setCurrency(r.payAmount?.currency ?? SITE_CURRENCY);
    }, setError);
  }, [parent, router]);

  if (error) return <ErrorState error={error} />;
  if (amount === null) return <PageSkeleton />;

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
    setBusy(true);
    setNotice(null);
    try {
      const r = await tradeApi.pay(parent, body);
      const redirect = redirectOf(r);
      if (redirect) {
        browser.go(redirect);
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
      if (r.paymentStatus === "REQUIRES_ACTION" && r.nextActionClientSecret) {
        await payment.current.handleNextAction(r.nextActionClientSecret);
      }
      router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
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
      {notice && <p role="alert" className="text-sm text-danger-600">{notice}</p>}
      {isZeroAmount(amount) ? (
        <>
          <p className="text-sm" data-testid="no-payment-needed">{tr("noPaymentNeeded")}</p>
          <Button loading={busy} onClick={placeOrder}>{tr("placeOrder")}</Button>
        </>
      ) : (
      <>
      {noCard && <CardMinimumNotice paypal={!!paypal} loaded={optionsLoaded} />}
      {available.length > 1 && !noCard && <MethodTabs value={method} onChange={setPayWith} available={available} />}
      {method === "WECHAT_PAY" && wechat ? (
        <>
          <WechatPayNote />
          <Button loading={busy} onClick={() => payInChannel(wechatMethodBody())}>{tr("pay")}</Button>
        </>
      ) : method === "ALIPAY" && alipay ? (
        <>
          <AlipayNote />
          <Button loading={busy} onClick={() => payInChannel(alipayMethodBody())}>{tr("pay")}</Button>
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
          <Button loading={busy} onClick={pay}>{tr("pay")}</Button>
        </>
      )}
      </>
      )}
    </div>
  );
}
