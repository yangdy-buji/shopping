"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { accountApi, type AddressResponse } from "@/lib/account";
import { aftersaleApi } from "@/lib/aftersale";
import { useTranslations, useLocale } from "next-intl";
import { formatDate, formatDateTime } from "@/lib/format";
import { formatAddressWithName, isChinaAddress } from "@/lib/address";

/**
 * 包裹因地址问题退回（售后 RTS_CHOICE，动作 CHOOSE_REDELIVERY）：7 天内从地址簿选一个地址免费重发一次，或直接退款（变更 iteration-4 #382）。
 * 不选的话到期自动退款。
 */
export function RedeliveryChoice({ aftersaleNo, deadline, onDone }: { aftersaleNo: string; deadline?: string; onDone: (msg: string) => void }) {
  const locale = useLocale();
  const tg = useTranslations("common");
  const t = useTranslations("aftersale.redeliveryChoice");
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [addressId, setAddressId] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    accountApi.addresses().then(
      (list) => {
        setAddresses(list);
        const preferred = list.find((a) => a.isDefault) ?? list[0];
        if (preferred?.id) setAddressId(preferred.id);
      },
      () => setAddresses([]),
    );
  }, []);

  const choose = async (reship: boolean) => {
    setBusy(true);
    setError(null);
    try {
      await aftersaleApi.redelivery(aftersaleNo, reship, reship ? addressId : undefined);
      onDone(reship ? t("reshipConfirmed") : t("refundOnTheWay"));
    } catch (e) {
      setError(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-label={t("packageReturned")} className="space-y-3 rounded-lg border border-line p-4 text-sm">
      <h2 className="font-semibold">{t("yourPackageCouldntBeDelivered")}</h2>
      <p>{t("theCarrierReturnedItBecause")}{deadline && (
          <>
            {t.rich("ifYouDontChooseByDate", { date: formatDate(deadline, locale), time: (chunks) => <time dateTime={deadline}>{chunks}</time> })}</>
        )}
      </p>
      {addresses && addresses.length > 0 ? (
        <label className="flex flex-col gap-1">{t("shipTo")}<select aria-label={t("shipTo")} value={addressId} onChange={(e) => setAddressId(e.target.value)} className="rounded border border-line p-2">
            {addresses.map((a) => (
              <option key={a.id} value={a.id}>
                {isChinaAddress(a.address)
                  ? formatAddressWithName(a.address)
                  : [a.address?.receiverName, a.address?.line1, a.address?.city, a.address?.region, a.address?.postalCode].filter(Boolean).join(", ")}
              </option>
            ))}
          </select>
        </label>
      ) : (
        addresses && (
          <p>
            {t.rich("addAnAddressToShip", { link: (chunks) => <a className="text-brand-600 underline" href="/account/addresses">{chunks}</a> })}</p>
        )
      )}
      {error && <p role="alert">{error}</p>}
      <div className="flex flex-wrap gap-3">
        <Button loading={busy} disabled={!addressId} onClick={() => choose(true)}>{t("shipItAgainForFree")}</Button>
        <Button variant="secondary" loading={busy} onClick={() => choose(false)}>{t("refundMeInstead")}</Button>
      </div>
    </section>
  );
}
