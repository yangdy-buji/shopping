"use client";

import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { isZeroAmount, tradeApi, type Receipt } from "@/lib/trade";
import { useSiteParams } from "@/components/site/site-params";
import { MoneyText } from "./parts";
import { useTranslations, useLocale } from "next-intl";
import { formatDate } from "@/lib/format";
import { formatReceiver } from "@/lib/address";
import { paymentBriefText } from "@/lib/payment-methods";

/**
 * 收据（买家端 #11 “下载收据”；iteration-4 #335）：付款后按订单快照即时生成，可打印（浏览器“另存为 PDF”）。
 * 父单维度列出各子单商品、单价、数量、金额，合计（商品、优惠、运费、销售税、州规定费用、实付）与已退款。
 */
export function ReceiptView({ parentOrderNo }: { parentOrderNo: string }) {
  const locale = useLocale();
  const { taxInclusive } = useSiteParams();
  const tr = useTranslations("trade.receiptView");
  const tpm = useTranslations("lib.paymentMethods");
  const [receipt, setReceipt] = useState<Receipt | null>(null);
  const [error, setError] = useState<unknown>(null);

  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    tradeApi.receipt(parentOrderNo).then(setReceipt, setError);
  }, [parentOrderNo, attempt]);

  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!receipt) return <PageSkeleton />;

  const t = receipt.totals;
  const discount = sum(t?.orderPromo?.amount, t?.coupon?.amount, t?.shippingDiscount?.amount);
  const refunded = receipt.refunded?.amount && receipt.refunded.amount !== "0.00" ? receipt.refunded : null;

  return (
    <article className="mx-auto max-w-2xl space-y-6 print:max-w-none" aria-label={tr("receipt")}>
      {/* 手机上按钮换到标题下方，不再挤成三行（买家自测 2026-12-18） */}
      <header className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between sm:gap-4">
        <div>
          <h1 className="text-2xl font-semibold">{tr("receipt")}</h1>
          <p className="text-sm text-ink-muted">{tr("orderReceipt", { parentOrderNo: receipt.parentOrderNo ?? "", receiptNo: receipt.receiptNo ?? "" })}
            {(receipt.revision ?? 1) > 1 ? tr("revised", { revision: String(receipt.revision) }) : ""}
          </p>
        </div>
        <Button variant="secondary" className="self-start whitespace-nowrap print:hidden" onClick={() => window.print()}>{tr("printOrSaveAsPDF")}</Button>
      </header>
      <dl className="grid grid-cols-2 gap-2 text-sm">
        <div><dt className="text-ink-muted">{tr("orderPlaced")}</dt><dd>{date(receipt.orderedAt, locale)}</dd></div>
        <div><dt className="text-ink-muted">{tr("paid")}</dt><dd>{date(receipt.paidAt, locale)}</dd></div>
        {receipt.paymentMethodBrief && (
          <div><dt className="text-ink-muted">{tr("paymentMethod")}</dt><dd>{paymentBriefText(receipt.paymentMethodBrief, tpm)}</dd></div>
        )}
        {receipt.shipTo && (
          <div>
            <dt className="text-ink-muted">{tr("shipTo")}</dt>
            <dd>
              {formatReceiver(receipt.shipTo)}
            </dd>
          </div>
        )}
      </dl>
      <table className="w-full text-sm">
        <thead>
          <tr className="border-b border-line text-left">
            <th className="py-1">{tr("item")}</th>
            <th className="py-1 text-right">{tr("qty")}</th>
            <th className="py-1 text-right">{tr("price")}</th>
            <th className="py-1 text-right">{tr("amount")}</th>
          </tr>
        </thead>
        <tbody>
          {(receipt.orders ?? []).flatMap((o) =>
            (o.lines ?? []).map((l) => (
              <tr key={`${o.orderNo}-${l.itemId}`} className="border-b border-line">
                <td className="py-1">
                  {l.title}
                  {l.itemType === "GIFT" ? tr("freeGift") : ""}
                </td>
                <td className="py-1 text-right">{l.quantity}</td>
                <td className="py-1 text-right"><MoneyText value={l.unitPrice} /></td>
                <td className="py-1 text-right"><MoneyText value={l.itemAmount ?? l.payAmount} /></td>
              </tr>
            )),
          )}
        </tbody>
      </table>
      {t && (
        <dl className="ml-auto max-w-xs space-y-1 text-sm" aria-label={tr("receiptTotals")}>
          <div className="flex justify-between"><dt>{tr("items")}</dt><dd><MoneyText value={t.itemAmount} /></dd></div>
          {discount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("savings")}</dt><dd><MoneyText value={{ amount: discount }} negative /></dd></div>
          )}
          <div className="flex justify-between"><dt>{tr("shipping")}</dt><dd><MoneyText value={t.freight} /></dd></div>
          {!(taxInclusive && isZeroAmount(t.tax?.amount)) && (
            <div className="flex justify-between"><dt>{tr("salesTax")}</dt><dd><MoneyText value={t.tax} /></dd></div>
          )}
          {t.regulatoryFee && t.regulatoryFee.amount !== "0.00" && (
            <div className="flex justify-between"><dt>{tr("stateFees")}</dt><dd><MoneyText value={t.regulatoryFee} /></dd></div>
          )}
          <div className="flex justify-between font-semibold"><dt>{tr("totalPaid")}</dt><dd><MoneyText value={t.payAmount} /></dd></div>
          {refunded && (
            <div className="flex justify-between"><dt>{tr("refunded")}</dt><dd><MoneyText value={refunded} negative /></dd></div>
          )}
        </dl>
      )}
    </article>
  );
}

function date(iso: string | undefined, locale: string): string {
  return iso ? formatDate(iso, locale, { year: "numeric", month: "short", day: "numeric" }) : "—";
}

/** 金额字符串相加（分为单位，避免浮点误差）。 */
export function sum(...amounts: (string | undefined)[]): string {
  const cents = amounts.reduce((acc, a) => acc + (a ? Math.round(Number(a) * 100) : 0), 0);
  return (cents / 100).toFixed(2);
}
