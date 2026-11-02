"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { trackingApi, TRACK_STATUS_TEXT, type DelayNotice, type PackageTracking } from "@/lib/tracking";

const date = (iso?: string) =>
  iso ? new Date(iso).toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric" }) : "";
const dateTime = (iso?: string) => (iso ? new Date(iso).toLocaleString("en-US") : "");

/**
 * 订单详情的物流（买家端 #11 / #12）：逐包裹展示承运商、运单号（揽收前是否展示由后台设置决定）、预计送达与轨迹；
 * FTC 发货延迟通知（新的预计发货日，“同意等待 / 取消并全额退款”）。接口失败时不影响订单详情其余部分。
 */
export function ShipmentTracking({ orderNo }: { orderNo: string }) {
  const [packages, setPackages] = useState<PackageTracking[]>([]);
  const [notices, setNotices] = useState<DelayNotice[]>([]);
  const [message, setMessage] = useState<string | null>(null);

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
    try {
      const updated = await trackingApi.respond(orderNo, n.deliveryNo!, n.seq!, response);
      setNotices((all) => all.map((x) => (x.deliveryNo === n.deliveryNo && x.seq === n.seq ? updated : x)));
      setMessage(response === "CONSENT" ? "Thanks — we'll ship as soon as it's ready." : "We'll cancel these items and refund you in full.");
    } catch (e) {
      setMessage(e instanceof ApiError ? e.message : "We couldn't save your response.");
    }
  };

  if (!packages.length && !notices.length) return null;
  return (
    <section aria-label="Shipments" className="space-y-4">
      {notices
        .filter((n) => n.respondable || n.response)
        .map((n) => (
          <div key={`${n.deliveryNo}-${n.seq}`} role="region" aria-label="Shipping delay" className="rounded border border-line p-3 text-sm">
            <p className="font-medium">Your order is delayed</p>
            <p>
              We couldn&apos;t ship by {date(n.originalShipBy)}.{" "}
              {n.newShipBy ? `The new expected ship date is ${date(n.newShipBy)}.` : "We can't give a new ship date yet."}
            </p>
            {n.respondable ? (
              <>
                <p className="text-ink-muted">
                  {n.consentRequired
                    ? `Please respond by ${dateTime(n.consentDeadlineAt)} or the order will be canceled and refunded.`
                    : `If we don't hear from you by ${dateTime(n.consentDeadlineAt)}, we'll treat it as your OK to wait.`}
                </p>
                <div className="mt-2 flex gap-2">
                  <Button onClick={() => respond(n, "CONSENT")}>Wait for it</Button>
                  <Button variant="secondary" onClick={() => respond(n, "CANCEL")}>
                    Cancel for a full refund
                  </Button>
                </div>
              </>
            ) : (
              <p className="text-ink-muted">{n.response === "CANCEL" ? "You chose to cancel." : "You agreed to wait."}</p>
            )}
          </div>
        ))}
      {message && (
        <p role="status" className="text-sm">
          {message}
        </p>
      )}
      {packages.map((p, i) => (
        <div key={p.packageNo} className="rounded border border-line p-3 text-sm">
          <div className="flex flex-wrap justify-between gap-2">
            <h2 className="font-semibold">
              Package {i + 1} of {packages.length} · {TRACK_STATUS_TEXT[p.trackStatus ?? ""] ?? p.trackStatus}
            </h2>
            {p.estimatedDelivery && p.trackStatus !== "DELIVERED" && <span>Estimated delivery {date(p.estimatedDelivery)}</span>}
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
              " · Label created, waiting for pickup"
            )}
          </p>
          {p.deliveredAt && <p>Delivered {dateTime(p.deliveredAt)}</p>}
          {(p.events ?? []).length > 0 && (
            <ol className="mt-2 space-y-1" aria-label="Tracking history">
              {(p.events ?? []).map((e, j) => (
                <li key={j} className="flex flex-wrap gap-2">
                  <time dateTime={e.eventTime}>{dateTime(e.eventTime)}</time>
                  <span>{e.description ?? TRACK_STATUS_TEXT[e.status ?? ""]}</span>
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
