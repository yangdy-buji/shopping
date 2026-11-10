"use client";

import { useEffect, useState } from "react";
import { DelayNoticeCard } from "./delay-notice-card";
import { trackingApi, type DelayNotice, type PackageTracking } from "@/lib/tracking";
import { useTranslations, useLocale } from "next-intl";
import { codeText } from "@/i18n/types";
import { formatDate, formatDateTime } from "@/lib/format";

const date = (iso: string | undefined, locale: string) => formatDate(iso, locale, { month: "short", day: "numeric", year: "numeric" });
const dateTime = (iso: string | undefined, locale: string) => formatDateTime(iso, locale);

/**
 * 订单详情的物流（买家端 #11 / #12）：逐包裹展示承运商、运单号（揽收前是否展示由后台设置决定）、预计送达与轨迹；
 * FTC 发货延迟通知（新的预计发货日，“同意等待 / 取消并全额退款”）。接口失败时不影响订单详情其余部分。
 */
export function ShipmentTracking({ orderNo }: { orderNo: string }) {
  const locale = useLocale();
  const ttk = useTranslations("lib.tracking");
  const t = useTranslations("trade.trackingView");
  const [packages, setPackages] = useState<PackageTracking[]>([]);
  const [notices, setNotices] = useState<DelayNotice[]>([]);

  useEffect(() => {
    trackingApi.tracking(orderNo).then(
      (r) => setPackages(Array.isArray(r) ? r : []),
      () => setPackages([]),
    );
    trackingApi.delayNotices(orderNo).then(
      (r) => setNotices(Array.isArray(r) ? r : []),
      () => setNotices([]),
    );
  }, [orderNo]);

  const respond = async (n: DelayNotice, response: "CONSENT" | "CANCEL") => {
    const updated = await trackingApi.respond(orderNo, n.deliveryNo!, n.seq!, response);
    setNotices((all) => all.map((x) => (x.deliveryNo === n.deliveryNo && x.seq === n.seq ? updated : x)));
  };

  if (!packages.length && !notices.length) return null;
  return (
    <section aria-label={t("shipments")} className="space-y-4">
      {notices
        .filter((n) => n.respondable || n.canCancel || (n.outcome && n.outcome !== "CLOSED"))
        .map((n) => (
          <DelayNoticeCard key={`${n.deliveryNo}-${n.seq}`} notice={n} onRespond={(r) => respond(n, r)} />
        ))}
      {packages.map((p, i) => (
        <div key={p.packageNo} className="rounded border border-line p-3 text-sm">
          <div className="flex flex-wrap justify-between gap-2">
            <h2 className="font-semibold">{t("packageOf", { value: String(i + 1), length: String(packages.length), value2: codeText(ttk, "status", p.trackStatus) })}
            </h2>
            {p.estimatedDelivery && p.trackStatus !== "DELIVERED" && <span>{t("estimatedDelivery", { estimatedDelivery: date(p.estimatedDelivery, locale) })}</span>}
          </div>
          <p>
            {p.carrierName}
            {p.trackingNo ? (
              <>
                {" · "}
                {p.trackingUrl ? (
                  <a className="underline" href={p.trackingUrl} target="_blank" rel="noopener noreferrer">
                    {p.trackingNo}
                  </a>
                ) : (
                  p.trackingNo
                )}
              </>
            ) : (
              t("labelCreatedWaitingForPickup")
            )}
          </p>
          {p.deliveredAt && <p>{t("delivered", { deliveredAt: dateTime(p.deliveredAt, locale) })}</p>}
          {(p.events ?? []).length > 0 && (
            <ol className="mt-2 space-y-1" aria-label={t("trackingHistory")}>
              {(p.events ?? []).map((e, j) => (
                <li key={j} className="flex flex-wrap gap-2">
                  <time dateTime={e.eventTime}>{dateTime(e.eventTime, locale)}</time>
                  <span>{e.description ?? codeText(ttk, "status", e.status, "")}</span>
                  {e.location && <span className="text-ink-muted">{e.location}</span>}
                </li>
              ))}
            </ol>
          )}
        </div>
      ))}
    </section>
  );
}
