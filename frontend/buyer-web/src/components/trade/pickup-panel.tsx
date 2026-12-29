"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import QRCode from "qrcode";
import { useEffect, useRef, useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { Button } from "@/components/ui/button";
import { formatDateTime } from "@/lib/format";
import { dayNameOf, hoursText } from "@/lib/opening-hours";
import { tradeApi, type PickupCode, type PickupInfo } from "@/lib/trade";
import { StorePlace } from "./store-place";

/** 按门店所在时区（站点业务日时区）写时刻。 */
export function usePickupTime(): (at: string | undefined) => string {
  const locale = useLocale();
  const { businessZone: timeZone } = useSiteParams();
  return (at) => (at ? formatDateTime(at, locale, { month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hour12: false, timeZone }) : "");
}

/** 自提订单的标题：备货中 / 待取货 / 已取货；其余（已取消等）用订单状态文案。 */
export function pickupTitleKey(status: string | undefined, orderStatus: string | undefined, uncollected = false): "preparing" | "ready" | "pickedUp" | null {
  if (uncollected) return null; // 逾期未取已结案：用订单状态文案
  if (orderStatus === "CLOSED" || orderStatus === "WAIT_PAY" || orderStatus === "COMPLETED") return null;
  if (status === "READY_FOR_PICKUP") return "ready";
  if (status === "DELIVERED") return "pickedUp";
  return status === undefined || status === "PENDING_PICKUP_PREP" ? "preparing" : null;
}

/** 订单页的到店自提（cn-#144）：进度、取货码、门店与营业时间；代替收货地址和物流。 */
export function PickupPanel({ orderNo, orderStatus, canceling = false, pickup, onChanged }: { orderNo: string; orderStatus?: string; canceling?: boolean; pickup: PickupInfo; onChanged: () => void }) {
  const t = useTranslations("trade.pickup");
  const locale = useLocale();
  const time = usePickupTime();
  const [showCode, setShowCode] = useState(false);
  const [now] = useState(() => Date.now());
  const open = orderStatus === "WAIT_SHIP";
  // 刚提交取消时门店确认标记还没写上（异步）：按订单的取消状态先收起取货码，提示同一句话
  const refunding = !!pickup.refunding || canceling;
  const waiting = !!pickup.cancelWaitingForStore || (canceling && !!pickup.cancelNeedsStoreCheck);
  const ready = open && pickup.status === "READY_FOR_PICKUP" && !refunding;
  const dayName = dayNameOf(locale);
  const hours = hoursText(pickup.businessHours, dayName, t("to"));
  const staffed = hoursText(pickup.staffedHours, dayName, t("to"));
  return (
    <section aria-labelledby="pickup-heading" className="space-y-4 vs-card p-4 md:p-6" data-testid="pickup-panel">
      <h2 id="pickup-heading" className="text-lg font-bold">{t("section")}</h2>
      {pickup.pickupNo && (
        <p className="text-sm">
          <span className="text-xl font-bold">{t("pickupNo", { no: pickup.pickupNo })}</span>
          {pickup.packageCount ? <span className="ml-3 text-ink-muted">{t("packages", { count: pickup.packageCount })}</span> : null}
        </p>
      )}
      {open && waiting && <p role="status" className="text-sm font-medium">{t("cancelWaiting")}</p>}
      {open && refunding && !waiting && <p role="status" className="text-sm font-medium">{t("refunding")}</p>}
      {open && !refunding && pickup.status !== "READY_FOR_PICKUP" && (
        <p className="text-sm">{pickup.expectedReadyAt ? t("expectedReady", { time: time(pickup.expectedReadyAt) }) : t("preparingNote")}</p>
      )}
      {pickup.pickedUpAt && <p className="text-sm">{t("pickedUpAt", { time: time(pickup.pickedUpAt) })}</p>}
      {pickup.closedUncollectedAt && <p role="status" className="text-sm font-medium">{t("closedUncollected", { time: time(pickup.closedUncollectedAt) })}</p>}
      {open && !refunding && pickup.cancelUntil && Date.parse(pickup.cancelUntil) > now && (
        <p className="text-sm text-ink-muted">{t(ready ? "cancelUntilReady" : "cancelUntil", { time: time(pickup.cancelUntil) })}</p>
      )}
      {ready && (
        <div className="space-y-3">
          {pickup.holdUntil && <p className="text-sm font-medium">{t("holdUntil", { time: time(pickup.holdUntil) })}</p>}
          {pickup.dueAmount && <p className="text-sm font-medium">{t("due", { amount: pickup.dueAmount })}</p>}
          <p className="text-sm text-ink-muted">{pickup.selfService ? t("selfHow") : t("staffHow")}</p>
          {showCode && <PickupCodeView orderNo={orderNo} onStopped={onChanged} />}
          <Button variant={showCode ? "ghost" : undefined} onClick={() => setShowCode(!showCode)}>{showCode ? t("hideCode") : t("showCode")}</Button>
        </div>
      )}
      <dl className="grid gap-x-6 gap-y-2 border-t border-line pt-4 text-sm sm:grid-cols-[auto_1fr]">
        <dt className="text-ink-muted">{t("address")}</dt>
        <dd>
          <span className="font-medium">{pickup.storeName}</span>
          {pickup.storeAddress && <span className="block">{pickup.storeAddress}</span>}
          {pickup.note && <span className="block text-ink-muted">{pickup.note}</span>}
          {pickup.storeAddress && (
            <StorePlace
              name={pickup.storeName ?? ""}
              address={pickup.storeAddress}
              longitude={pickup.storePlace?.longitude}
              latitude={pickup.storePlace?.latitude}
              photos={pickup.storePlace?.photos}
            />
          )}
        </dd>
        {pickup.storePhone && (
          <>
            <dt className="text-ink-muted">{t("phone")}</dt>
            <dd><a className="text-brand-600 underline" href={`tel:${pickup.storePhone}`}>{pickup.storePhone}</a></dd>
          </>
        )}
        {hours.length > 0 && (
          <>
            <dt className="text-ink-muted">{t("hours")}</dt>
            <dd>{hours.map((h) => <span key={h} className="block">{h}</span>)}</dd>
          </>
        )}
        {staffed.length > 0 && (
          <>
            <dt className="text-ink-muted">{t("staffed")}</dt>
            <dd>{staffed.map((h) => <span key={h} className="block">{h}</span>)}</dd>
          </>
        )}
      </dl>
      {(pickup.closedDates ?? []).length > 0 && <p className="text-sm text-ink-muted">{t("closed", { dates: (pickup.closedDates ?? []).join(", ") })}</p>}
    </section>
  );
}

/** 取货二维码：按后端给的间隔换新，页面在后台时不换；后端拒绝（已取走、已取消、已过期）时停下并让订单页刷新；断网时保留旧码并重试。 */
function PickupCodeView({ orderNo, onStopped }: { orderNo: string; onStopped: () => void }) {
  const t = useTranslations("trade.pickup");
  const tg = useTranslations("common");
  const [code, setCode] = useState<PickupCode | null>(null);
  const [svg, setSvg] = useState("");
  const [error, setError] = useState<string | null>(null);
  const stopped = useRef(onStopped);
  useEffect(() => {
    stopped.current = onStopped;
  }, [onStopped]);

  useEffect(() => {
    let done = false;
    let timer = 0;
    const tick = async () => {
      try {
        const c = await tradeApi.pickupCode(orderNo);
        const qr = await QRCode.toString(c.token ?? "", { type: "svg", margin: 1, errorCorrectionLevel: "M" });
        if (done) return;
        setError(null);
        setCode(c);
        setSvg(qr);
        window.clearTimeout(timer);
        timer = window.setTimeout(refresh, (c.refreshAfterSeconds ?? 60) * 1000);
      } catch (e) {
        if (done) return;
        setError(errorMessage(e, tg("genericError")));
        if (e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 429) {
          // 后端明确拒绝（已取走、已取消、已过期）：停下并刷新订单
          done = true;
          setCode(null);
          stopped.current();
        } else {
          // 断网、网关错误、限流：保留还没过期的码，稍后再取
          window.clearTimeout(timer);
          timer = window.setTimeout(refresh, 10_000);
        }
      }
    };
    // 页面在后台时不换，也不再排下一次；切回来由 visibilitychange 接着换
    const refresh = () => {
      if (!done && document.visibilityState === "visible") void tick();
    };
    void tick();
    // 切回页面时旧码可能已过期，立即换新
    document.addEventListener("visibilitychange", refresh);
    return () => {
      done = true;
      window.clearTimeout(timer);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [orderNo, tg]);

  if (error && !code) return <p role="alert" className="text-sm text-danger-600">{error}</p>;
  if (!code) return <p role="status" className="text-sm text-ink-muted">{t("codeLoading")}</p>;
  return (
    <div className="space-y-2 text-center" data-testid="pickup-code">
      <div
        role="img"
        aria-label={t("codeAlt")}
        className="mx-auto w-56 bg-white vs-box p-2"
        // 二维码 SVG 由 qrcode 库从服务端令牌生成，不含用户输入
        dangerouslySetInnerHTML={{ __html: svg }}
      />
      <p className="font-mono text-lg tracking-widest">{t("codeText", { code: code.code ?? "" })}</p>
      <p className="text-xs text-ink-muted">{t("codeHint")}</p>
      {error && <p role="alert" className="text-sm text-danger-600">{error}</p>}
    </div>
  );
}
