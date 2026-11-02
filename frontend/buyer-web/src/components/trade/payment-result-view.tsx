"use client";

import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { TrackEvent } from "@/components/consent/track-event";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { orderParams } from "@/lib/analytics";
import { tradeApi, type PaymentResult } from "@/lib/trade";
import { MoneyText } from "./parts";

const POLL_MS = 2000;
const MAX_POLLS = 15;

/**
 * 支付结果页（买家端 #9）：成功、处理中、失败三种状态；3DS 回跳（Stripe 带 payment_intent 参数回到本页）与提交后都按父单轮询，
 * 处理中每 2 秒查一次、最多 30 秒，之后提示稍后在订单列表查看。一次付款拆成多个子单时仍按一张订单展示各发货组。
 */
export function PaymentResultView({ parent }: { parent: string }) {
  const [result, setResult] = useState<PaymentResult | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [polls, setPolls] = useState(0);

  useEffect(() => {
    let cancelled = false;
    tradeApi.paymentResult(parent).then(
      (r) => !cancelled && setResult(r),
      (e) => !cancelled && setError(e),
    );
    return () => {
      cancelled = true;
    };
  }, [parent, polls]);

  useEffect(() => {
    if (result?.status !== "PROCESSING" || polls >= MAX_POLLS) return;
    const t = setTimeout(() => setPolls((n) => n + 1), POLL_MS);
    return () => clearTimeout(t);
  }, [result, polls]);

  if (error) return <ErrorState error={error} />;
  if (!result) return <PageSkeleton />;

  const firstOrder = result.orders?.[0]?.orderNo;
  return (
    <div className="space-y-6">
      {result.status === "SUCCEEDED" &&
        // purchase 按子单记录（transaction_id = 子单号，与 refund 对得上）；支付路由上先入队、离开后补发并按子单号去重
        (result.orders ?? []).map((o) => <TrackEvent key={o.orderNo} event="purchase" params={orderParams(o)} />)}
      {result.status === "SUCCEEDED" && (
        <div role="status" className="space-y-1">
          <h1 className="text-2xl font-semibold">Thank you, your order is placed</h1>
          <p>Order {result.parentOrderNo} · <MoneyText value={result.payAmount} /></p>
          <p className="text-sm text-ink-muted">We&apos;ve emailed your order confirmation and receipt.</p>
        </div>
      )}
      {result.status === "PROCESSING" && (
        <div role="status">
          <h1 className="text-2xl font-semibold">We&apos;re confirming your payment</h1>
          <p className="text-sm text-ink-muted">
            {polls >= MAX_POLLS ? "This is taking longer than usual. Check your orders in a few minutes." : "This usually takes a few seconds."}
          </p>
        </div>
      )}
      {result.status === "FAILED" && (
        <div role="alert" className="space-y-2">
          <h1 className="text-2xl font-semibold">Payment didn&apos;t go through</h1>
          <p>Your order is saved. Try another card before the payment window closes.</p>
          <Button asChild>
            <a href={`/pay?parent=${encodeURIComponent(parent)}`}>Try again</a>
          </Button>
        </div>
      )}
      {result.status === "CLOSED" && (
        <div role="alert">
          <h1 className="text-2xl font-semibold">This order was canceled</h1>
          <p>The payment window closed before payment was completed.</p>
        </div>
      )}
      <section aria-label="Shipments" className="space-y-3">
        {(result.orders ?? []).map((o, i) => (
          <div key={o.orderNo} className="rounded-lg border border-line p-4">
            <h2 className="font-medium">
              {(result.orders?.length ?? 0) > 1 ? `Shipment ${i + 1} of ${result.orders?.length}` : "Your items"}
              {o.subText ? ` · ${o.subText}` : ""}
            </h2>
            <ul className="mt-2 space-y-1 text-sm">
              {(o.lines ?? []).map((l) => (
                <li key={l.itemId}>
                  {l.title} × {l.quantity}
                </li>
              ))}
            </ul>
          </div>
        ))}
      </section>
      {firstOrder && (
        <Button asChild variant="secondary">
          <a href={`/orders/${encodeURIComponent(firstOrder)}`}>View order</a>
        </Button>
      )}
    </div>
  );
}
