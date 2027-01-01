"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { tradeApi, type InstantInfo, type InstantRider } from "@/lib/trade";
import { usePickupTime } from "./pickup-panel";

const STAGES = ["PREPARING", "FINDING_RIDER", "RIDER_ASSIGNED", "RIDER_AT_STORE", "DELIVERING", "DELIVERY_FAILED", "DELIVERED", "CANCELED"] as const;
type Stage = (typeof STAGES)[number];
const WITH_RIDER: Stage[] = ["RIDER_ASSIGNED", "RIDER_AT_STORE", "DELIVERING"];
/** 骑手状态变得快，配送没结束时定时刷新订单（页面在后台时不刷）。 */
const REFRESH_MS = 30_000;

/** 即时配送的页面标题；没有进度或阶段不认识时为 null，用订单状态文案。 */
export function instantStage(instant: InstantInfo | undefined, orderStatus: string | undefined): Exclude<Stage, "CANCELED"> | null {
  if (!instant || orderStatus === "COMPLETED") return null;
  return STAGES.find((s): s is Exclude<Stage, "CANCELED"> => s === instant.stage && s !== "CANCELED") ?? null;
}

/** 订单页的同城即时配送（cn-#170）：备货与骑手进度、联系骑手；代替物流轨迹。 */
export function InstantPanel({ orderNo, instant, canceling = false, onRefresh }: { orderNo: string; instant: InstantInfo; canceling?: boolean; onRefresh: () => void }) {
  const t = useTranslations("trade.instantPanel");
  const time = usePickupTime();
  const refresh = useRef(onRefresh);
  useEffect(() => {
    refresh.current = onRefresh;
  }, [onRefresh]);
  const stage = STAGES.find((s) => s === instant.stage) ?? "PREPARING";
  const active = stage !== "DELIVERED" && stage !== "CANCELED";
  useEffect(() => {
    if (!active) return;
    const timer = window.setInterval(() => {
      if (document.visibilityState === "visible") refresh.current();
    }, REFRESH_MS);
    return () => window.clearInterval(timer);
  }, [active]);

  const stopping = active && (canceling || !!instant.canceling);
  return (
    <section aria-labelledby="instant-heading" className="space-y-3 vs-card p-4 text-sm md:p-6" data-testid="instant-panel">
      <h2 id="instant-heading" className="text-lg font-bold">{t("section")}</h2>
      {stopping ? (
        <p role="status" className="font-medium">{t("canceling")}</p>
      ) : (
        <p role="status">
          {stage === "PREPARING" && instant.expectedReadyAt
            ? t("expectedReady", { time: time(instant.expectedReadyAt) })
            : stage === "FINDING_RIDER" && instant.delayed
              ? t("delayed")
              : t(`note.${stage}`)}
        </p>
      )}
      {!stopping && WITH_RIDER.includes(stage) && <RiderContact key={stage} orderNo={orderNo} />}
      {instant.storeName && (
        <p className="text-ink-muted">
          {instant.distanceMeters == null ? t("from", { store: instant.storeName }) : t("fromDistance", { store: instant.storeName, km: (instant.distanceMeters / 1000).toFixed(1) })}
        </p>
      )}
    </section>
  );
}

/** 点开才向配送公司查骑手电话，不随页面加载。 */
function RiderContact({ orderNo }: { orderNo: string }) {
  const t = useTranslations("trade.instantPanel");
  const tg = useTranslations("common");
  const [rider, setRider] = useState<InstantRider | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const show = async () => {
    setBusy(true);
    setError(null);
    try {
      setRider(await tradeApi.orderRider(orderNo));
    } catch (e) {
      setError(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };
  if (rider?.phone) {
    return (
      <p>
        {rider.name ? t("rider", { name: rider.name }) : t("riderUnnamed")}{" "}
        <a className="font-semibold text-brand-600 underline" href={`tel:${rider.phone}`}>{rider.phone}</a>
      </p>
    );
  }
  return (
    <div className="space-y-2">
      <Button variant="secondary" disabled={busy} onClick={show}>{t("contactRider")}</Button>
      {rider && <p role="status">{t("noRiderPhone")}</p>}
      {error && <p role="alert" className="text-danger-600">{error}</p>}
    </div>
  );
}
