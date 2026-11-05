"use client";

import { serviceStatusText } from "@/lib/services";
import { errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { OrderVirtualSection } from "@/components/vouchers/vouchers";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { cancelLabel } from "@/lib/aftersale";
import { groupByParent, lineAttrText, statusText, tradeApi, type BuyerActionCode, type OrderDetail, type OrderPage } from "@/lib/trade";
import { ShipmentTracking } from "./tracking-view";
import { AddressChangePanel } from "./address-change";
import { MoneyText } from "./parts";
import { GENERIC_ERROR } from "@/lib/copy";
import { PaymentForm, type PaymentHandle } from "./payment-form";
import { NEW_CARD, paymentMethodBody, SavedPaymentPicker, type PaymentChoice } from "./saved-payment-methods";
import { paypalApi, paypalConfig, paypalMethodBody, type PayPalConfig } from "@/lib/paypal";
import { PayPalButton } from "./paypal-button";
import { MethodTabs, type PayWith } from "./method-tabs";

/** 订单列表页签（交易 BuyerOrderTab）。 */
const TABS = [
  ["ALL", "All"],
  ["WAIT_PAY", "Payment pending"],
  ["WAIT_SHIP", "Ordered"],
  ["SHIPPED", "Shipped"],
  ["COMPLETED", "Delivered"],
  ["AFTERSALE", "Returns & refunds"],
] as const satisfies readonly (readonly [string, string])[];
type OrderTab = (typeof TABS)[number][0];

/** 付款后取消的提示（冷静期外为“申请取消”，结果以是否已发货为准）与取消失败兜底文案，详情页两处取消共用。 */
const CANCEL_REQUESTED_TEXT =
  "We've received your cancellation request. If the order hasn't shipped, you'll get a full refund.";
const CANCEL_FAILED_TEXT = "We couldn't cancel this order.";

/**
 * 订单列表（买家端 #10）：一次付款（父单）展示为一张订单卡片，卡片内按子单列出商品与各自状态；卡片状态取进度最靠前的子单；
 * 可执行操作原样来自后端（OrderActionPolicy）。
 */
export function OrdersView() {
  const [tab, setTab] = useState<OrderTab>("ALL");
  const [page, setPage] = useState<OrderPage | null>(null);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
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

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Your orders</h1>
      <div role="tablist" className="flex flex-wrap gap-2">
        {TABS.map(([code, label]) => (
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
              setTab(code);
            }}
          >
            {label}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="orders-panel" aria-labelledby={`orders-tab-${tab}`}>
        {error ? (
          <ErrorState error={error} />
        ) : !page ? (
          <PageSkeleton />
        ) : (page.items ?? []).length === 0 ? (
          <EmptyState title="No orders yet" action={{ label: "Start shopping", href: "/" }} />
        ) : (
          <ul className="space-y-4">
            {groupByParent(page.items ?? []).map((g) => (
              <li key={g.parentOrderNo} className="rounded-lg border border-line p-4" data-testid={`order-${g.parentOrderNo}`}>
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <p className="font-semibold">{statusText(g.status)}</p>
                  <p className="text-sm text-ink-muted">Order {g.parentOrderNo}</p>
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
                      <a className="text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(c.orderNo ?? "")}`}>
                        View details
                      </a>
                    </div>
                  </div>
                ))}
                {g.status === "WAIT_PAY" && (
                  <Button asChild className="mt-3">
                    <a href={`/pay?parent=${encodeURIComponent(g.parentOrderNo)}`}>Pay now</a>
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </div>
    </div>
  );
}

/** 订单详情（买家端 #11）：状态时间线、收货地址、商品、价格明细、支付方式；去支付、取消（只在后端给出可执行时显示）。 */
export function OrderDetailView({ orderNo }: { orderNo: string }) {
  const [order, setOrder] = useState<OrderDetail | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [changingAddress, setChangingAddress] = useState(false);
  const router = useRouter();

  const load = () => tradeApi.order(orderNo).then(setOrder, setError);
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
  const receipt = action("DOWNLOAD_RECEIPT");
  const p = order.price;
  const delivered = order.status === "SHIPPED" || order.status === "COMPLETED";
  // 服务券 / 数字凭证（迭代 5 切片 5A）：没有物流，展示券与凭证；退款按次 / 按份
  const viewCode = action("VIEW_CODE");

  const doCancel = async (paid: boolean) => {
    try {
      await tradeApi.cancel(orderNo);
      await load();
      setNotice(
        paid
          ? CANCEL_REQUESTED_TEXT
          : "Your order was canceled.",
      );
    } catch (e) {
      setNotice(errorMessage(e, CANCEL_FAILED_TEXT));
    }
  };

  /** 再次购买：加入购物车后提示；有未能加入的商品时列出标题。 */
  const doRebuy = async () => {
    try {
      const r = await tradeApi.rebuy(orderNo);
      const skipped = r.unavailableTitles ?? [];
      setNotice(
        (r.added ?? 0) > 0
          ? `Added ${r.added} item${r.added === 1 ? "" : "s"} to your cart.` +
              (skipped.length > 0 ? ` Not available: ${skipped.join(", ")}.` : "")
          : "These items aren't available right now.",
      );
      if ((r.added ?? 0) > 0) router.push("/cart");
    } catch (e) {
      setNotice(errorMessage(e, GENERIC_ERROR));
    }
  };

  const doCancelAfterPay = async () => {
    const deadline = cancelAfterPay?.deadline;
    try {
      await tradeApi.cancel(orderNo);
      await load();
      setNotice(
        !deadline
          ? CANCEL_REQUESTED_TEXT
          : cancelLabel(deadline) === "Cancel order"
            ? "Your order is being canceled. Your refund will go back to your original payment method."
            : "We're trying to stop your shipment. If it has already left our warehouse, you can return it after delivery.",
      );
    } catch (e) {
      setNotice(errorMessage(e, CANCEL_FAILED_TEXT));
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{order.statusText}</h1>
        <p className="text-sm text-ink-muted">Order {order.parentOrderNo}</p>
        {order.subText && <p className="text-sm">{order.subText}</p>}
      </div>
      {notice && <p role="status" className="text-sm">{notice}</p>}
      <ol className="flex flex-wrap gap-4 text-sm" aria-label="Order timeline">
        {(order.timeline ?? []).map((t) => (
          <li key={t.label}>
            <span className="font-medium">{t.label}</span>{" "}
            <time dateTime={t.at}>{t.at ? new Date(t.at).toLocaleString("en-US") : ""}</time>
          </li>
        ))}
      </ol>
      {order.receiver && (
        <section aria-label="Shipping address" className="text-sm">
          <h2 className="font-semibold">Ship to</h2>
          <p>
            {order.receiver.name}, {order.receiver.line1}, {order.receiver.city}, {order.receiver.state} {order.receiver.zip}
          </p>
        </section>
      )}
      {viewCode ? <OrderVirtualSection orderNo={orderNo} /> : <ShipmentTracking orderNo={orderNo} />}
      <section aria-label="Items" className="space-y-2">
        {(order.lines ?? []).map((l) => (
          <div key={l.itemId} className="flex justify-between border-t border-line pt-2 text-sm">
            <span>
              {l.title}
              {l.saleAttrs && l.saleAttrs.length > 0 ? ` (${l.saleAttrs.join(" · ")})` : ""} × {l.quantity}
              {l.itemType === "GIFT" ? " · Free gift" : ""}
              {lineAttrText(l.extAttrs) && <span className="block text-ink-muted">{lineAttrText(l.extAttrs)}</span>}
              {l.service ? (
                <span className="block text-ink-muted" data-testid="service-line">
                  {serviceStatusText(l.service.status)}
                  {l.service.appointmentText ? ` · ${l.service.appointmentText}` : ""}
                </span>
              ) : null}
            </span>
            <span className="flex items-center gap-3">
              {l.service?.workOrderNo && (
                <a className="text-brand-600 underline" href={`/account/services/${encodeURIComponent(l.service.workOrderNo)}`}>
                  {order.actions?.some((a) => a.code === `BOOK_SERVICE:${l.itemId}`)
                    ? "Book a time"
                    : order.actions?.some((a) => a.code === `RESCHEDULE_SERVICE:${l.itemId}`)
                      ? "Change time"
                      : "View service"}
                </a>
              )}
              {delivered && l.itemType !== "GIFT" && l.itemType !== "SERVICE" && (
                <a
                  className="text-brand-600 underline"
                  href={`/orders/${encodeURIComponent(orderNo)}/return?item=${encodeURIComponent(l.itemId ?? "")}`}
                >
                  {viewCode ? "Request a refund" : "Return or refund"}
                </a>
              )}
              <MoneyText value={l.payAmount} />
            </span>
          </div>
        ))}
      </section>
      {p && (
        <dl className="max-w-sm space-y-1 text-sm" aria-label="Price details">
          <div className="flex justify-between"><dt>Items</dt><dd><MoneyText value={p.itemAmount} /></dd></div>
          <div className="flex justify-between"><dt>Shipping</dt><dd><MoneyText value={p.freight} /></dd></div>
          <div className="flex justify-between"><dt>Sales tax</dt><dd><MoneyText value={p.tax} /></dd></div>
          {p.regulatoryFee && p.regulatoryFee.amount !== "0.00" && (
            <div className="flex justify-between"><dt>State fees</dt><dd><MoneyText value={p.regulatoryFee} /></dd></div>
          )}
          <div className="flex justify-between font-semibold"><dt>Total</dt><dd><MoneyText value={p.payAmount} /></dd></div>
          {/* dl 里只能有 dt / dd（或包住它们的 div），付款方式也写成一组（axe definition-list） */}
          {order.paymentMethodBrief && (
            <div className="flex justify-between text-ink-muted"><dt>Paid with</dt><dd>{order.paymentMethodBrief}</dd></div>
          )}
        </dl>
      )}
      <div className="flex gap-3">
        {pay?.enabled && (
          <Button onClick={() => router.push(`/pay?parent=${encodeURIComponent(order.parentOrderNo ?? "")}`)}>Pay now</Button>
        )}
        {cancel?.enabled && (
          <Button variant="secondary" onClick={() => doCancel(false)}>
            Cancel order
          </Button>
        )}
        <Button asChild variant="ghost">
          <a href={`/account/cases/new?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>Contact customer service</a>
        </Button>
        <Button asChild variant="ghost">
          <a href={`/account/cases/complaint?orderNo=${encodeURIComponent(order.orderNo ?? orderNo)}`}>File a complaint</a>
        </Button>
        {cancelAfterPay?.enabled && (
          <Button variant="secondary" onClick={doCancelAfterPay}>
            {cancelLabel(cancelAfterPay.deadline)}
          </Button>
        )}
        {rebuy?.enabled && (
          <Button variant="secondary" onClick={doRebuy}>
            Buy it again
          </Button>
        )}
        {receipt?.enabled && order.parentOrderNo && (
          <Button asChild variant="ghost">
            <a href={`/orders/receipt/${encodeURIComponent(order.parentOrderNo)}`}>View receipt</a>
          </Button>
        )}
        {modifyAddress?.enabled && !changingAddress && (
          <Button variant="secondary" onClick={() => setChangingAddress(true)}>
            Change address
          </Button>
        )}
        {cancelAfterPay && !cancelAfterPay.enabled && cancelAfterPay.reason && (
          <p className="text-sm text-ink-muted">{cancelAfterPay.reason}</p>
        )}
        {delivered && !viewCode && (
          <a className="self-center text-sm text-brand-600 underline" href={`/orders/${encodeURIComponent(orderNo)}/not-received`}>
            Didn&apos;t get your package?
          </a>
        )}
        <Link className="self-center text-sm text-brand-600 underline" href="/returns">
          Returns &amp; refunds
        </Link>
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
    </div>
  );
}

/** 重新支付（待付款订单“去支付”）：不延长付款时限；支付方式先收集再确认。 */
export function RepayView({ parent }: { parent: string }) {
  const [amount, setAmount] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 重新支付也可用已保存的卡（切片 P A28 的后续，接在订单“去支付”页）
  const [choice, setChoice] = useState<PaymentChoice>(NEW_CARD);
  const payment = useRef<PaymentHandle>(null);
  const router = useRouter();
  const [payWith, setPayWith] = useState<PayWith>("CARD");
  const [paypal, setPaypal] = useState<PayPalConfig | null>(null);

  useEffect(() => {
    if (!amount) return;
    let live = true;
    paypalApi.options(amount).then(
      (o) => live && setPaypal(paypalConfig(o)),
      () => live && setPaypal(null),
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
    }, setError);
  }, [parent, router]);

  if (error) return <ErrorState error={error} />;
  if (amount === null) return <PageSkeleton />;

  const pay = async () => {
    if (!payment.current) return;
    setBusy(true);
    setNotice(null);
    try {
      const token = choice.savedMethodId ? { token: undefined } : await payment.current.createConfirmationToken();
      if (!choice.savedMethodId && !token.token) {
        setNotice(("error" in token && token.error) || "Please check your payment details.");
        return;
      }
      const r = await tradeApi.pay(parent, paymentMethodBody(choice, token.token));
      if (r.paymentStatus === "REQUIRES_ACTION" && r.nextActionClientSecret) {
        await payment.current.handleNextAction(r.nextActionClientSecret);
      }
      router.push(`/checkout/result?parent=${encodeURIComponent(parent)}`);
    } catch (e) {
      setNotice(errorMessage(e, "Payment failed. Please try again."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-xl space-y-4">
      <h1 className="text-2xl font-semibold">Complete your payment</h1>
      <p>
        Order {parent} · <MoneyText value={{ amount, currency: "USD" }} />
      </p>
      {notice && <p role="alert" className="text-sm text-danger-600">{notice}</p>}
      {paypal && <MethodTabs value={payWith} onChange={setPayWith} />}
      {payWith === "PAYPAL" && paypal ? (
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
              setNotice(errorMessage(e, "Payment failed. Please try again."));
            } finally {
              setBusy(false);
            }
          }}
          onError={setNotice}
        />
      ) : (
        <>
          <SavedPaymentPicker value={choice} onChange={setChoice} />
          <div hidden={!!choice.savedMethodId}>
            <PaymentForm ref={payment} amount={amount} saveCard={choice.saveCard} />
          </div>
          <Button loading={busy} onClick={pay}>
            Pay
          </Button>
        </>
      )}
    </div>
  );
}
