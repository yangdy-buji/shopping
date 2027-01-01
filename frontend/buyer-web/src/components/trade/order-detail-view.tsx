"use client";

import { SelfOperatedTag } from "@/components/product/self-operated-tag";
import { serviceStatusText } from "@/lib/services";
import { useSiteCountry, useSiteParams } from "@/components/site/site-params";
import { InvoicePanel } from "./invoices";
import { errorMessage, formatMoney } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { OrderVirtualSection } from "@/components/vouchers/vouchers";
import { SourceSurvey } from "@/components/survey/source-survey";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { cancelLabel, isInstantCancel } from "@/lib/aftersale";
import {
  isZeroAmount,
  SITE_CURRENCY,
  lineAttrText,
  tradeApi,
  type BuyerActionCode,
  type OrderDetail,
} from "@/lib/trade";
import { ShipmentTracking } from "./tracking-view";
import { InstantPanel, instantStage } from "./instant-panel";
import { PickupPanel, pickupTitleKey } from "./pickup-panel";
import { AddressChangePanel } from "./address-change";
import { ConfirmAction } from "./confirm-action";
import { MoneyText } from "./parts";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";
import { codeText } from "@/i18n/types";
import { formatReceiver } from "@/lib/address";
import { paymentBriefText } from "@/lib/payment-methods";
import { SizedImage } from "@/components/ui/sized-image";

/** 时间线标签是服务端固定的英文（OrderViews.detail），按它找文案 key：“Cancellation requested” → CancellationRequested。 */
/** 时间线时刻：与订单列表同样写月份缩写，不带秒（买家自测 2026-12-18：原为 12/18/2026, 9:52:38 AM）。 */
const TIMELINE_FORMAT: Intl.DateTimeFormatOptions = { month: "short", day: "numeric", year: "numeric", hour: "numeric", minute: "2-digit" };

export function timelineKey(label?: string | null): string {
  return (label ?? "").replace(/\s+(\w)/g, (_, c: string) => c.toUpperCase());
}

/** 订单详情页与确认收货、取消确认（从 orders-view 拆出）。 */
/** 订单详情（买家端 #11）：状态时间线、收货地址、商品、价格明细、支付方式；去支付、取消（只在后端给出可执行时显示）。 */
/**
 * 确认收货（中国站，C4-2c，cn-#45）：先问一次再提交（与国内主流一致，确认后订单完成、开始算售后期）；
 * 动作的 deadline 是自动确认时间，按钮下提示。
 */
export function ConfirmReceipt({ deadline, onConfirm }: { deadline?: string; onConfirm: () => Promise<void> }) {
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
      className="flex basis-full flex-col gap-2 vs-box p-3"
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
export function ConfirmCancel({ label, question, onConfirm }: { label: string; question: string; onConfirm: () => Promise<void> }) {
  const tr = useTranslations("trade.ordersView");
  return (
    <ConfirmAction
      label={label}
      question={question}
      yes={tr("cancelYes")}
      no={tr("keepOrder")}
      testId="confirm-cancel-ask"
      onConfirm={onConfirm}
    />
  );
}

/** justPaid：刚付完款从支付结果页转来（地址带 paid=1，cn-#140），顶部显示“付款成功”；是否已付款以订单状态为准。 */
export function OrderDetailView({ orderNo, justPaid = false }: { orderNo: string; justPaid?: boolean }) {
  const { taxInclusive } = useSiteParams();
  const ta = useTranslations("lib.aftersale");
  const tsv = useTranslations("lib.services");
  const tg = useTranslations("common");
  const tr = useTranslations("trade.ordersView");
  const tpm = useTranslations("lib.paymentMethods");
  const tp = useTranslations("trade.pickup");
  const ti = useTranslations("trade.instantPanel");
  const locale = useLocale();
  const [order, setOrder] = useState<OrderDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [deleted, setDeleted] = useState(false);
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

  /** 定时刷新：取不到时保留页面上的订单，下次再取。 */
  const refreshQuietly = () => tradeApi.order(orderNo).then(setOrder, () => {});

  // 重试：清掉错误回到骨架屏，再取一次详情
  const retry = () => {
    setError(null);
    void load();
  };
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (deleted) return <EmptyState title={tr("orderDeleted")} action={{ label: tr("backToOrders"), href: "/orders" }} />;
  if (!order) return <PageSkeleton />;

  const action = (code: BuyerActionCode) => order.actions?.find((a) => a.code === code);
  const pay = action("PAY");
  const cancel = action("CANCEL");
  const cancelAfterPay = action("CANCEL_AFTER_PAY");
  const modifyAddress = action("MODIFY_ADDRESS");
  const rebuy = action("REBUY");
  const confirmReceipt = action("CONFIRM_RECEIPT");
  const receipt = action("DOWNLOAD_RECEIPT");
  const remove = action("DELETE");
  // 付款与未付款取消都按父单生效：一次下单拆成多个子单时要说明会影响全部（cn-#130）
  const siblings = order.parentOrderCount ?? 1;
  const showPaid = justPaid && !notice && !order.progress && order.status !== "WAIT_PAY" && order.status !== "CLOSED";
  const parentPay = order.parentPayAmount;
  const p = order.price;
  // 到店自提（cn-#144）：标题按备货进度写，门店信息代替收货地址与物流
  const pickup = order.pickup;
  const pickupTitle = pickup ? pickupTitleKey(pickup.status, order.status, !!pickup.closedUncollectedAt) : null;
  // 同城即时配送（cn-#170）：标题按骑手进度写，代替物流轨迹
  const instant = order.instant;
  const riderStage = instantStage(instant, order.status);
  const canceling = order.progress === "CANCELLATION_IN_PROGRESS" || (order.progress === "REFUND_IN_PROGRESS" && order.status === "WAIT_SHIP");
  const delivered = order.status === "SHIPPED" || order.status === "COMPLETED";
  // 按订单状态给出次要入口（变更 iteration-5 #1047）：没发过货就没有退货记录；没付款或发货前已取消的不给投诉（退款等问题找客服）。联系客服始终保留
  const everShipped = delivered || (order.timeline ?? []).some((t) => t.label === "Shipped") || !!order.pickup?.pickedUpAt;
  const canComplain = receipt?.enabled === true && (order.status !== "CLOSED" || everShipped);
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

  /** 删除当前子单（只对买家隐藏）；不能删时提示后端给出的原因。 */
  const doDelete = async () => {
    try {
      await tradeApi.deleteOrder(orderNo);
      setDeleted(true);
    } catch (e) {
      setNotice(errorMessage(e, tr("deleteFailed")));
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
            : after?.pickup?.cancelWaitingForStore || after?.pickup?.cancelNeedsStoreCheck
              ? tp("cancelWaiting")
              : after?.pickup || isInstantCancel(deadline)
                ? tr("cancelingWithRefund")
                : tr("stoppingShipment"),
      );
    } catch (e) {
      setNotice(errorMessage(e, tr("cancelFailed")));
    }
  };

  const cancelPaid = cancelAfterPay && (
    <ConfirmCancel
      label={cancelLabel(cancelAfterPay.deadline, ta)}
      question={pickup?.cancelNeedsStoreCheck && !zeroPay ? tr("cancelPickupQuestion") : zeroPay ? tr("cancelQuestion") : tr("cancelPaidQuestion")}
      onConfirm={doCancelAfterPay}
    />
  );

  return (
    <div className="space-y-6">
      <Link href="/orders" className="inline-flex min-h-11 items-center text-sm font-medium text-brand-700"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true" focusable="false" className="mr-1"><path d="M15 6l-6 6 6 6" /></svg>{tr("backToOrders")}</Link>
      <div>
        {/* 承运商退回途中不再显示 “Shipped”（变更 iteration-5 #746） */}
        <h1 className="text-2xl font-semibold">{order.returningToSender ? tr("returningToSender") : pickupTitle ? tp(pickupTitle) : riderStage ? ti(`title.${riderStage}`) : order.statusText}</h1>
        <p className="text-sm text-ink-muted">{tr("order", { parentOrderNo: order.parentOrderNo ?? "" })} <SelfOperatedTag show={order.selfOperated} /></p>
        {/* 进行中的取消 / 退款（后端判定，变更 iteration-5 #743）优先于副标题 */}
        {order.progress ? (
          <p className="text-sm font-medium" data-testid="order-progress">{codeText(tr, "progress", order.progress, order.subText)}</p>
        ) : (
          order.subText && <p className="text-sm">{order.subText}</p>
        )}
      </div>
      {notice && <p role="status" className="text-sm">{notice}</p>}
      {showPaid && (
        <>
          <p role="status" className="vs-box p-3 text-sm font-medium" data-testid="just-paid">{tr("paymentReceived")}</p>
          <SourceSurvey orderNo={orderNo} />
        </>
      )}
      <ol className="flex flex-wrap gap-4 text-sm" aria-label={tr("orderTimeline")}>
        {(order.timeline ?? []).map((t) => (
          <li key={t.label}>
            <span className="font-medium">{codeText(tr, "timeline", timelineKey(t.label), t.label)}</span>{" "}
            <time dateTime={t.at}>{formatDateTime(t.at, locale, TIMELINE_FORMAT)}</time>
          </li>
        ))}
      </ol>
      {order.receiver && !pickup && (
        <section aria-label={tr("shippingAddress")} className="text-sm">
          <h2 className="font-semibold">{tr("shipTo")}</h2>
          <p>
            {formatReceiver(order.receiver)}
          </p>
        </section>
      )}
      {pickup ? (
        <PickupPanel orderNo={orderNo} orderStatus={order.status} canceling={canceling} pickup={pickup} onChanged={() => void load()} />
      ) : instant ? (
        <InstantPanel orderNo={orderNo} instant={instant} canceling={canceling} onRefresh={() => void refreshQuietly()} />
      ) : viewCode ? (
        <OrderVirtualSection orderNo={orderNo} />
      ) : (
        <ShipmentTracking orderNo={orderNo} />
      )}
      <section aria-label={tr("items")} className="vs-card space-y-3 p-4 md:p-6">
        {(order.lines ?? []).map((l) => (
          <div key={l.itemId} className="flex items-start justify-between gap-3 border-b border-line pb-3 text-sm last:border-b-0 last:pb-0">
            {/* 商品缩略图（买家自测 2026-12-18：订单详情只有文字，与列表、收据不一致） */}
            {l.image ? (
              <SizedImage use="thumb" src={l.image} alt="" className="h-16 w-16 shrink-0 rounded-[var(--radius-control)] object-cover" />
            ) : null}
            <span className="min-w-0 flex-1">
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
              {/* 售后入口由后端按商品行判定（变更 iteration-5 #1048）：可申请 / 已在处理中 / 都不给 */}
              {action(`VIEW_RETURN:${l.itemId}`)?.enabled && (
                <Link className="text-brand-600 underline" href="/returns">{tr("viewReturnStatus")}</Link>
              )}
              {action(`APPLY_RETURN:${l.itemId}`)?.enabled && (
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
        {p && (
        <dl className="ml-auto max-w-sm space-y-1 text-sm" aria-label={tr("priceDetails")}>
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
            <div className="flex justify-between text-ink-muted"><dt>{tr("paidWith")}</dt><dd>{paymentBriefText(order.paymentMethodBrief, tpm)}</dd></div>
          )}
        </dl>
        )}
      </section>
      {/* items-center：展开的取消确认框较高时，同一行的按钮不被拉伸成大圆（买家验收）；确认框独占一行 */}
      <div className="flex flex-wrap items-center gap-3">
        {pay?.enabled && (
          <Button onClick={() => router.push(`/pay?parent=${encodeURIComponent(order.parentOrderNo ?? "")}`)}>{tr("payNow")}</Button>
        )}
        {cancel?.enabled && (
          <ConfirmCancel label={tr("cancelOrder")} question={siblings > 1 ? tr("cancelAllQuestion", { count: siblings }) : tr("cancelQuestion")} onConfirm={() => doCancel(false)} />
        )}
        {cancelAfterPay?.enabled && !pickup && cancelPaid}
        {confirmReceipt?.enabled && <ConfirmReceipt deadline={confirmReceipt.deadline} onConfirm={doConfirmReceipt} />}
        {rebuy?.enabled && (
          <Button variant="secondary" onClick={doRebuy}>{tr("buyItAgain")}</Button>
        )}
        {receipt?.enabled && order.parentOrderNo && (
          <Button asChild variant="secondary">
            <a href={`/orders/receipt/${encodeURIComponent(order.parentOrderNo)}`}>{tr("viewReceipt")}</a>
          </Button>
        )}
        {modifyAddress?.enabled && !changingAddress && (
          <Button variant="secondary" onClick={() => setChangingAddress(true)}>{tr("changeAddress")}</Button>
        )}
        {/* 自提单默认不露出取消，收在“更多”里（用户 2026-12-28，cn-#144） */}
        {cancelAfterPay?.enabled && pickup && (
          <details className="text-sm" data-testid="order-more">
            <summary className="cursor-pointer text-ink-muted">{tr("more")}</summary>
            <div className="mt-2">{cancelPaid}</div>
          </details>
        )}
        {remove?.enabled && (
          <ConfirmAction
            variant="ghost"
            label={tr("deleteOrder")}
            question={tr("deleteQuestion")}
            yes={tr("deleteYes")}
            no={tr("deleteNo")}
            testId="confirm-delete-ask"
            onConfirm={doDelete}
          />
        )}
        {pay?.enabled && siblings > 1 && parentPay && (
          <p className="basis-full text-sm text-ink-muted">
            {tr("payAllNote", { count: siblings, amount: formatMoney({ amount: parentPay.amount ?? "0", currency: parentPay.currency ?? SITE_CURRENCY }, locale) })}
          </p>
        )}
        {cancelAfterPay && !cancelAfterPay.enabled && cancelAfterPay.reason && (
          <p className="text-sm text-ink-muted">{cancelAfterPay.reason}</p>
        )}
        {action("REPORT_NOT_RECEIVED")?.enabled && (
          <a className="self-center text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(orderNo)}/not-received`}>{pickup ? tp("notReceived") : tr("didntGetYourPackage")}</a>
        )}
      </div>
      {/* 次要入口单独一行、统一为文字链接（买家自测 2026-12-18：按钮、幽灵按钮与下划线链接混排） */}
      <div className="flex flex-wrap gap-x-5 gap-y-2 text-sm">
        <a className="text-brand-700 underline" href={`/account/cases/new?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>{tr("contactCustomerService")}</a>
        {canComplain && (
          <a className="text-brand-700 underline" href={`/account/cases/complaint?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>{tr("fileAComplaint")}</a>
        )}
        {everShipped && <Link className="text-brand-700 underline" href="/returns">{tr("returnsRefunds")}</Link>}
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
      {chinaSite && <InvoicePanel orderNo={order.orderNo ?? orderNo} orderStatus={order.status} cancelRequested={canceling} />}
    </div>
  );
}
