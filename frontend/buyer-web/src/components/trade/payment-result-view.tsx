"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { useSiteCountry } from "@/components/site/site-params";
import { Button } from "@/components/ui/button";
import { TrackEvent } from "@/components/consent/track-event";
import { SourceSurvey } from "@/components/survey/source-survey";
import { ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { orderParams } from "@/lib/analytics";
import { isZeroAmount, paidOrderHref, tradeApi, type PaymentResult } from "@/lib/trade";
import { MoneyText } from "./parts";
import { useLocale, useTranslations } from "next-intl";
import { formatDateTime } from "@/lib/format";

const POLL_MS = 2000;
const MAX_POLLS = 15;

/**
 * 支付结果页（买家端 #9）：成功、处理中、失败三种状态；3DS 回跳（Stripe 带 payment_intent 参数回到本页）与提交后都按父单轮询，
 * 处理中每 2 秒查一次、最多 30 秒，之后提示稍后在订单列表查看，并给“再查一次”按钮（重置计数、重新轮询一轮）。一次付款拆成多个子单时仍按一张订单展示各发货组。
 * 中国站付款成功且只有一张子单时直接换到订单详情（用户 2026-12-28，cn-#139）；拆成多单时留在本页列出各单。
 * 从支付宝、微信切回浏览器时立即重新查一轮：后台标签页的计时器会被系统放慢或已轮询到上限。
 * actionFailed（地址带 action=failed，review 2026-12-19 U-02）：提交后银行验证这一步报错或被取消。状态仍是处理中或失败时立即提示
 * 并给出重新支付入口，不必等轮询到失败；状态以服务端为准，已成功或已关闭时不提示。
 */
export function PaymentResultView({ parent, actionFailed = false }: { parent: string; actionFailed?: boolean }) {
  const tr = useTranslations("trade.paymentResultView");
  const locale = useLocale();
  const router = useRouter();
  const chinaSite = useSiteCountry() === "CN";
  const [result, setResult] = useState<PaymentResult | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [polls, setPolls] = useState(0);
  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    let cancelled = false;
    // 微信扫码 / 小程序付款后回到本页：带 sync 让服务端主动查单（只对微信支付等待买家操作的尝试生效）
    tradeApi.paymentResult(parent, true).then(
      (r) => !cancelled && setResult(r),
      (e) => !cancelled && setError(e),
    );
    return () => {
      cancelled = true;
    };
  }, [parent, polls, attempt]);

  useEffect(() => {
    if (result?.status !== "PROCESSING" || polls >= MAX_POLLS) return;
    const t = setTimeout(() => setPolls((n) => n + 1), POLL_MS);
    return () => clearTimeout(t);
  }, [result, polls]);

  const processing = result?.status === "PROCESSING";
  useEffect(() => {
    if (!processing) return;
    const onVisible = () => {
      if (document.visibilityState !== "visible") return;
      setPolls(0);
      retry();
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [processing, retry]);

  const paidOrder =
    chinaSite && result?.status === "SUCCEEDED" && result.orders?.length === 1 ? result.orders[0]?.orderNo : undefined;
  useEffect(() => {
    if (paidOrder) router.replace(paidOrderHref(paidOrder));
  }, [paidOrder, router]);

  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!result) return <PageSkeleton />;

  const firstOrder = result.orders?.[0]?.orderNo;
  const timedOut = polls >= MAX_POLLS;
  return (
    <div className="space-y-6">
      {result.status === "SUCCEEDED" &&
        // purchase 按子单记录（transaction_id = 子单号，与 refund 对得上）；支付路由上先入队、离开后补发并按子单号去重
        (result.orders ?? []).map((o) => <TrackEvent key={o.orderNo} event="purchase" params={orderParams(o)} />)}
      {result.status === "SUCCEEDED" && (
        <div role="status" className="space-y-1">
          <h1 className="text-2xl font-semibold">{tr("thankYouYourOrderIs")}</h1>
          <p>{tr.rich("order", { parentOrderNo: result.parentOrderNo ?? "", moneyText: () => <MoneyText value={result.payAmount} /> })}</p>
          <p className="text-sm text-ink-muted">{tr("weveEmailedYourOrderConfirmation")}</p>
        </div>
      )}
      {/* 支付后自报来源问卷（平台 SPI 计划 K3）：一个父单只问一次，用第一个子单号作答，答案写到每个子单 */}
      {result.status === "SUCCEEDED" && firstOrder && <SourceSurvey orderNo={firstOrder} />}
      {result.status === "PROCESSING" && (
        <div role="status">
          {/* 零元单（变更 iteration-5 #781）：没有付款，支付已内部记“无需支付”、订单推进中 */}
          <h1 className="text-2xl font-semibold">
            {isZeroAmount(result.payAmount?.amount) ? tr("werePlacingYourOrder") : tr("wereConfirmingYourPayment")}
          </h1>
          <p className="text-sm text-ink-muted">
            {timedOut ? tr("thisIsTakingLongerThan") : tr("thisUsuallyTakesAFew")}
          </p>
          {/* 轮询到上限后给“再查一次”（review 2026-12-19：原来只换一行说明，买家只能自己刷新）：计数归零，重新取数并继续轮询 */}
          {timedOut && (
            <Button variant="secondary" className="mt-3" onClick={() => setPolls(0)} data-testid="check-again">
              {tr("checkAgain")}
            </Button>
          )}
          {/* 没付款就退回来的买家：查了一轮仍没到账才给去付款的入口，避免已付款的人重复付款（cn-#139） */}
          {timedOut && chinaSite && (
            <p className="mt-3 text-sm">
              <a className="text-brand-700 underline" href={`/pay?parent=${encodeURIComponent(parent)}`} data-testid="not-paid-yet">
                {tr("notPaidYet")}
              </a>
            </p>
          )}
        </div>
      )}
      {result.status === "PROCESSING" && actionFailed && (
        <div role="alert" className="space-y-2" data-testid="action-failed">
          <p>{tr("actionFailed")}</p>
          <Button asChild>
            <a href={`/pay?parent=${encodeURIComponent(parent)}`}>{tr("tryAgain")}</a>
          </Button>
        </div>
      )}
      {result.status === "FAILED" && (
        <div role="alert" className="space-y-2">
          <h1 className="text-2xl font-semibold">{tr("paymentDidntGoThrough")}</h1>
          {actionFailed && <p data-testid="action-failed">{tr("actionFailed")}</p>}
          <p>{tr("yourOrderIsSavedTry")}</p>
          {/* 付款截止时间按买家本地时间显示（验收 2026-12-17）：未扣款，截止前换卡重试，过期订单自动取消 */}
          {result.payDeadline && (
            <p className="text-sm" data-testid="pay-deadline">
              {tr("payByDeadline", { deadline: formatDateTime(result.payDeadline, locale, { dateStyle: "medium", timeStyle: "short" }) })}
            </p>
          )}
          <Button asChild>
            <a href={`/pay?parent=${encodeURIComponent(parent)}`}>{tr("tryAgain")}</a>
          </Button>
        </div>
      )}
      {result.status === "CLOSED" && (
        <div role="alert">
          <h1 className="text-2xl font-semibold">{tr("thisOrderWasCanceled")}</h1>
          <p>{tr("thePaymentWindowClosedBefore")}</p>
        </div>
      )}
      <section aria-label={tr("shipments")} className="space-y-3">
        {(result.orders ?? []).map((o, i) => (
          <div key={o.orderNo} className="vs-card p-4">
            <h2 className="font-medium">
              {(result.orders?.length ?? 0) > 1 ? tr("shipmentOf", { index: String(i + 1), total: String(result.orders?.length) }) : tr("yourItems")}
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
          <a href={`/orders/${encodeURIComponent(firstOrder)}`}>{tr("viewOrder")}</a>
        </Button>
      )}
    </div>
  );
}
