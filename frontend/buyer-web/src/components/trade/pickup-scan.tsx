"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import { tradeApi, type ScannedPickup } from "@/lib/trade";
import { codeText } from "@/i18n/types";
import { dayNameOf, hoursText } from "@/lib/opening-hours";
import { usePickupTime } from "./pickup-panel";

/** 扫包裹标签后的自助取件页（cn-#144，设计 24 页 §5.4.1）：核对取货号与商品 → 确认取走。打开页面不出库。 */
export function PickupScan({ token }: { token: string }) {
  const t = useTranslations("trade.pickup");
  const locale = useLocale();
  const tg = useTranslations("common");
  const time = usePickupTime();
  const [p, setP] = useState<ScannedPickup | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    tradeApi.scanPickup(token).then(setP, setError);
  }, [token, attempt]);

  // 扫错包裹或标签失效：重试没有用。扫错的请买家核对取货号；标签失效的可能就是自己的包裹，只显示后端的“请找店员”
  if (error instanceof ApiError && (error.code === "FUL_PICKUP_NOT_YOURS" || error.code === "FUL_PICKUP_LABEL_INVALID")) {
    return <EmptyState title={error.message} description={error.code === "FUL_PICKUP_NOT_YOURS" ? t("wrongLabelHint") : undefined} action={{ label: t("myOrders"), href: "/orders" }} />;
  }
  if (error) return <ErrorState error={error} onRetry={retry} />;
  if (!p) return <PageSkeleton />;

  const confirm = async () => {
    setBusy(true);
    setNotice(null);
    try {
      setP(await tradeApi.confirmPickup(token));
    } catch (e) {
      setNotice(errorMessage(e, tg("genericError")));
      // 确认时情况可能刚变（已取消、门店关了自助）：重新取一次，页面写明原因
      tradeApi.scanPickup(token).then(setP, () => {});
    } finally {
      setBusy(false);
    }
  };

  const order = `/orders/${encodeURIComponent(p.orderNo ?? "")}`;
  const staffed = hoursText(p.staffedHours, dayNameOf(locale), t("to"));
  const hours = p.block === "STORE_CLOSED" ? hoursText(p.businessHours, dayNameOf(locale), t("to")) : [];
  return (
    <div className="mx-auto max-w-md space-y-5">
      <h1 className="text-2xl font-semibold">{p.pickedUpAt ? t("done") : t("scanTitle")}</h1>
      <section className="space-y-3 vs-card p-4">
        <p className="text-3xl font-bold">{p.pickupNo}</p>
        <p className="text-sm text-ink-muted">
          {t("scanOrder", { no: p.orderNo ?? "" })} · {t("packages", { count: p.packageCount ?? 1 })}
        </p>
        <h2 className="text-sm font-semibold">{t("scanItems")}</h2>
        <ul className="space-y-1 text-sm">
          {(p.items ?? []).map((i, n) => (
            <li key={n}>{i.title} × {i.quantity}</li>
          ))}
        </ul>
      </section>
      {p.pickedUpAt ? (
        <>
          <p role="status" className="text-sm">{t("doneNote", { time: time(p.pickedUpAt) })}</p>
          <Button asChild><Link href={order}>{t("viewOrder")}</Link></Button>
        </>
      ) : p.block ? (
        <div className="space-y-2 text-sm" data-testid="pickup-block">
          <p role="alert" className="font-medium">{codeText(t, "block", p.block)}</p>
          {(p.block === "SELF_OFF" || p.block === "OVER_LIMIT" || p.block === "PRICE_DUE" || p.block === "EXPIRED") && <p>{t("findStaff")}</p>}
          {hours.length > 0 && <p className="text-ink-muted">{t("hours")} {hours.join(", ")}</p>}
          {staffed.length > 0 && <p className="text-ink-muted">{t("staffed")} {staffed.join(", ")}</p>}
          {p.storePhone && <p>{t("phone")} <a className="text-brand-600 underline" href={`tel:${p.storePhone}`}>{p.storePhone}</a></p>}
          <Link className="inline-block text-brand-600 underline" href={order}>{t("viewOrder")}</Link>
        </div>
      ) : (
        <div className="space-y-3">
          <p className="text-sm">{t("confirmHint")}</p>
          <Button loading={busy} onClick={confirm}>{t("confirm")}</Button>
        </div>
      )}
      {notice && <p role="alert" className="text-sm text-danger-600">{notice}</p>}
    </div>
  );
}
