"use client";

import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { tradeApi, type Receipt } from "@/lib/trade";
import { MoneyText } from "./parts";

/**
 * 收据（买家端 #11 “下载收据”；iteration-4 #335）：付款后按订单快照即时生成，可打印（浏览器“另存为 PDF”）。
 * 父单维度列出各子单商品、单价、数量、金额，合计（商品、优惠、运费、销售税、州规定费用、实付）与已退款。
 */
export function ReceiptView({ parentOrderNo }: { parentOrderNo: string }) {
  const [receipt, setReceipt] = useState<Receipt | null>(null);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    tradeApi.receipt(parentOrderNo).then(setReceipt, setError);
  }, [parentOrderNo]);

  if (error) return <ErrorState error={error} />;
  if (!receipt) return <PageSkeleton />;

  const t = receipt.totals;
  const discount = sum(t?.orderPromo?.amount, t?.coupon?.amount, t?.shippingDiscount?.amount);
  const refunded = receipt.refunded?.amount && receipt.refunded.amount !== "0.00" ? receipt.refunded : null;

  return (
    <article className="mx-auto max-w-2xl space-y-6 print:max-w-none" aria-label="Receipt">
      <header className="flex items-start justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Receipt</h1>
          <p className="text-sm text-ink-muted">
            Order {receipt.parentOrderNo} · Receipt {receipt.receiptNo}
            {(receipt.revision ?? 1) > 1 ? ` (revised ${receipt.revision})` : ""}
          </p>
        </div>
        <Button variant="secondary" className="print:hidden" onClick={() => window.print()}>
          Print or save as PDF
        </Button>
      </header>
      <dl className="grid grid-cols-2 gap-2 text-sm">
        <div><dt className="text-ink-muted">Order placed</dt><dd>{date(receipt.orderedAt)}</dd></div>
        <div><dt className="text-ink-muted">Paid</dt><dd>{date(receipt.paidAt)}</dd></div>
        {receipt.paymentMethodBrief && (
          <div><dt className="text-ink-muted">Payment method</dt><dd>{receipt.paymentMethodBrief}</dd></div>
        )}
        {receipt.shipTo && (
          <div>
            <dt className="text-ink-muted">Ship to</dt>
            <dd>
              {receipt.shipTo.name}, {receipt.shipTo.city}, {receipt.shipTo.state} {receipt.shipTo.zip}
            </dd>
          </div>
        )}
      </dl>
      <table className="w-full text-sm">
        <thead>
          <tr className="border-b border-line text-left">
            <th className="py-1">Item</th>
            <th className="py-1 text-right">Qty</th>
            <th className="py-1 text-right">Price</th>
            <th className="py-1 text-right">Amount</th>
          </tr>
        </thead>
        <tbody>
          {(receipt.orders ?? []).flatMap((o) =>
            (o.lines ?? []).map((l) => (
              <tr key={`${o.orderNo}-${l.itemId}`} className="border-b border-line">
                <td className="py-1">
                  {l.title}
                  {l.itemType === "GIFT" ? " (free gift)" : ""}
                </td>
                <td className="py-1 text-right">{l.quantity}</td>
                <td className="py-1 text-right"><MoneyText value={l.unitPrice} /></td>
                <td className="py-1 text-right"><MoneyText value={l.payAmount} /></td>
              </tr>
            )),
          )}
        </tbody>
      </table>
      {t && (
        <dl className="ml-auto max-w-xs space-y-1 text-sm" aria-label="Receipt totals">
          <div className="flex justify-between"><dt>Items</dt><dd><MoneyText value={t.itemAmount} /></dd></div>
          {discount !== "0.00" && (
            <div className="flex justify-between"><dt>Savings</dt><dd><MoneyText value={{ amount: discount }} negative /></dd></div>
          )}
          <div className="flex justify-between"><dt>Shipping</dt><dd><MoneyText value={t.freight} /></dd></div>
          <div className="flex justify-between"><dt>Sales tax</dt><dd><MoneyText value={t.tax} /></dd></div>
          {t.regulatoryFee && t.regulatoryFee.amount !== "0.00" && (
            <div className="flex justify-between"><dt>State fees</dt><dd><MoneyText value={t.regulatoryFee} /></dd></div>
          )}
          <div className="flex justify-between font-semibold"><dt>Total paid</dt><dd><MoneyText value={t.payAmount} /></dd></div>
          {refunded && (
            <div className="flex justify-between"><dt>Refunded</dt><dd><MoneyText value={refunded} negative /></dd></div>
          )}
        </dl>
      )}
    </article>
  );
}

function date(iso: string | undefined): string {
  return iso ? new Date(iso).toLocaleDateString("en-US", { year: "numeric", month: "short", day: "numeric" }) : "—";
}

/** 金额字符串相加（分为单位，避免浮点误差）。 */
export function sum(...amounts: (string | undefined)[]): string {
  const cents = amounts.reduce((acc, a) => acc + (a ? Math.round(Number(a) * 100) : 0), 0);
  return (cents / 100).toFixed(2);
}
