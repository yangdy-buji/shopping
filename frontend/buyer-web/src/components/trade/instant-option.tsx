"use client";

import { useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { Button } from "@/components/ui/button";
import { accountApi } from "@/lib/account";
import { wgs84ToGcj02 } from "@/lib/gcj02";
import type { MoneyData } from "@/lib/trade";
import { MoneyText } from "./parts";

/** 同城即时配送（cn-#170）。不能送时 available = false 并带原因。 */
export interface InstantData {
  available: boolean;
  reasonCode?: string;
  reason?: string;
  storeName?: string;
  distanceMeters?: number;
  fee?: MoneyData;
  minAmount?: MoneyData;
  readyAt?: string;
}

/** 选项里的说明：能送时写配送费、距离与预计送出时间，不能送时写原因；有起送价时总是写明。 */
export function InstantSummary({ d }: { d: InstantData }) {
  const t = useTranslations("trade.fulfillMode");
  const locale = useLocale();
  const { businessZone: timeZone } = useSiteParams();
  const ready = d.readyAt && new Date(d.readyAt).toLocaleTimeString(locale, { hour: "2-digit", minute: "2-digit", hour12: false, timeZone });
  return (
    <>
      <span className="block text-ink-muted">
        {d.available ? t.rich("instantFee", { money: () => <MoneyText value={d.fee} />, km: ((d.distanceMeters ?? 0) / 1000).toFixed(1) }) : d.reason}
      </span>
      {d.available && ready && <span className="block text-ink-muted">{t("instantReadyAt", { time: ready })}</span>}
      {d.minAmount && <span className="block text-ink-muted">{t.rich("instantMin", { money: () => <MoneyText value={d.minAmount} /> })}</span>}
    </>
  );
}

/** 定位误差超过这个距离（米）不用：电脑按网络定位常差几公里，会算错配送费、送错地方。 */
const MAX_ACCURACY = 100;

function locate(): Promise<GeolocationPosition> {
  return new Promise((resolve, reject) =>
    navigator.geolocation.getCurrentPosition(resolve, reject, { enableHighAccuracy: true, timeout: 15_000, maximumAge: 0 }),
  );
}

/** 收货地址没有地图位置时，人在收货地址的买家点一下，用浏览器定位标上；只在点了以后才取位置。 */
export function MarkLocation({ addressId, onMarked }: { addressId: string; onMarked: () => Promise<unknown> }) {
  const t = useTranslations("trade.fulfillMode");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const mark = async () => {
    setBusy(true);
    setError(undefined);
    try {
      if (!navigator.geolocation) return setError(t("locateFailed"));
      const { coords } = await locate();
      if (coords.accuracy > MAX_ACCURACY) return setError(t("locateInaccurate"));
      const a = (await accountApi.addresses()).find((x) => x.id === addressId);
      if (!a?.id || !a.address) return setError(t("locateFailed"));
      await accountApi.updateAddress(a.id, { ...a.address, ...wgs84ToGcj02(coords.longitude, coords.latitude) }, !!a.verified, !!a.isDefault, a.version ?? 0);
      await onMarked();
    } catch {
      setError(t("locateFailed"));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="space-y-1">
      <Button type="button" variant="secondary" loading={busy} onClick={mark}>{t("locate")}</Button>
      <p className="text-xs text-ink-muted">{t("locateHint")}</p>
      {error && <p role="alert" className="text-sm text-danger-600">{error}</p>}
    </div>
  );
}
