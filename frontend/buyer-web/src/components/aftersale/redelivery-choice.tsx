"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { accountApi, type AddressResponse } from "@/lib/account";
import { aftersaleApi } from "@/lib/aftersale";
import { GENERIC_ERROR } from "@/lib/copy";

/**
 * 包裹因地址问题退回（售后 RTS_CHOICE，动作 CHOOSE_REDELIVERY）：7 天内从地址簿选一个地址免费重发一次，或直接退款（变更 iteration-4 #382）。
 * 不选的话到期自动退款。
 */
export function RedeliveryChoice({ aftersaleNo, deadline, onDone }: { aftersaleNo: string; deadline?: string; onDone: (msg: string) => void }) {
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
      onDone(reship ? "We'll ship your order again to the new address at no cost." : "Your refund is on the way.");
    } catch (e) {
      setError(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-label="Package returned" className="space-y-3 rounded-lg border border-line p-4 text-sm">
      <h2 className="font-semibold">Your package couldn&apos;t be delivered</h2>
      <p>
        The carrier returned it because of an address problem. Choose an address and we&apos;ll ship it again for free, or get a refund.
        {deadline && (
          <>
            {" "}
            If you don&apos;t choose by <time dateTime={deadline}>{new Date(deadline).toLocaleDateString("en-US")}</time>, we&apos;ll refund you.
          </>
        )}
      </p>
      {addresses && addresses.length > 0 ? (
        <label className="flex flex-col gap-1">
          Ship to
          <select aria-label="Ship to" value={addressId} onChange={(e) => setAddressId(e.target.value)} className="rounded border border-line p-2">
            {addresses.map((a) => (
              <option key={a.id} value={a.id}>
                {[a.address?.receiverName, a.address?.line1, a.address?.city, a.address?.region, a.address?.postalCode].filter(Boolean).join(", ")}
              </option>
            ))}
          </select>
        </label>
      ) : (
        addresses && (
          <p>
            <a className="text-brand-600 underline" href="/account/addresses">
              Add an address
            </a>{" "}
            to ship it again.
          </p>
        )
      )}
      {error && <p role="alert">{error}</p>}
      <div className="flex flex-wrap gap-3">
        <Button loading={busy} disabled={!addressId} onClick={() => choose(true)}>
          Ship it again for free
        </Button>
        <Button variant="secondary" loading={busy} onClick={() => choose(false)}>
          Refund me instead
        </Button>
      </div>
    </section>
  );
}
