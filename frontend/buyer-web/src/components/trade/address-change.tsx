"use client";

import { ApiError, newIdempotencyKey } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { accountApi, type AddressResponse } from "@/lib/account";
import { tradeApi, type AddressChangePreview } from "@/lib/trade";
import { MoneyText } from "./parts";

/** 不可改原因 → 买家文案（专题“交易状态机与钱货一致性”§8）。 */
export const ADDRESS_REASON_TEXT: Record<string, string> = {
  OUTBOUND: "Your package has already shipped. Contact the carrier to redirect it, or contact customer service.",
  LIMIT_REACHED: "The shipping address can only be changed twice per order.",
  FEE_INCREASED: "This change would increase your order total. You can cancel for free and place a new order.",
  UNDELIVERABLE: "We can't ship this order to that address.",
  AFTERSALE_IN_PROGRESS: "A cancellation or return is already in progress for this order.",
  NOT_MODIFIABLE: "The shipping address can't be changed for this order.",
};

function line(a: AddressResponse): string {
  const d = a.address;
  return [d?.receiverName, d?.line1, d?.line2, d?.city, `${d?.region ?? ""} ${d?.postalCode ?? ""}`.trim()]
    .filter((x) => x && x.length > 0)
    .join(", ");
}

/**
 * 付款后改收货地址（买家端订单详情“Change address”）：从已保存地址中选择 → 试算（是否可改、应退差额、新的预计送达）→ 确认。
 * 一次修改作用于整笔订单（父单）的全部包裹；差额自动原路退回，结果异步。
 */
export function AddressChangePanel({
  parentOrderNo,
  onDone,
  onClose,
}: {
  parentOrderNo: string;
  onDone: (message: string) => void;
  onClose: () => void;
}) {
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [preview, setPreview] = useState<AddressChangePreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const key = useRef(newIdempotencyKey());

  useEffect(() => {
    accountApi.addresses().then(setAddresses, () => setError("We couldn't load your addresses."));
  }, []);

  const choose = async (id: string) => {
    setSelected(id);
    setPreview(null);
    setError(null);
    try {
      setPreview(await tradeApi.previewAddressChange(parentOrderNo, id));
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "We couldn't check this address.");
    }
  };

  const confirm = async () => {
    if (!selected || !preview) return;
    setBusy(true);
    setError(null);
    try {
      const r = await tradeApi.changeAddress(parentOrderNo, selected, preview.addressVersion ?? 1, key.current);
      const refund = r.refundAmount?.amount && r.refundAmount.amount !== "0.00" ? r.refundAmount : null;
      onDone(
        refund
          ? `Shipping address updated. We're refunding $${refund.amount} to your original payment method.`
          : "Shipping address updated.",
      );
    } catch (e) {
      key.current = newIdempotencyKey();
      setError(e instanceof ApiError ? e.message : "We couldn't change the address.");
    } finally {
      setBusy(false);
    }
  };

  const refund = preview?.refundAmount;
  return (
    <section aria-label="Change shipping address" className="space-y-3 rounded-lg border border-line p-4">
      <h2 className="font-semibold">Change shipping address</h2>
      <p className="text-sm text-ink-muted">The new address applies to every package in this order.</p>
      {addresses === null && !error && <p className="text-sm">Loading addresses…</p>}
      {addresses && addresses.length === 0 && (
        <p className="text-sm">
          You have no saved addresses. <a className="text-brand-600 underline" href="/account/addresses">Add an address</a>
        </p>
      )}
      <ul className="space-y-2">
        {(addresses ?? []).map((a) => (
          <li key={a.id}>
            <label className="flex items-start gap-2 text-sm">
              <input
                type="radio"
                name="new-address"
                checked={selected === a.id}
                onChange={() => choose(a.id ?? "")}
              />
              <span>{line(a)}</span>
            </label>
          </li>
        ))}
      </ul>
      {preview && !preview.modifiable && (
        <p role="alert" className="text-sm text-danger-600">
          {ADDRESS_REASON_TEXT[preview.reasonCode ?? ""] ?? ADDRESS_REASON_TEXT.NOT_MODIFIABLE}
        </p>
      )}
      {preview?.modifiable && (
        <div className="space-y-1 text-sm" data-testid="address-preview">
          {refund && refund.amount !== "0.00" ? (
            <p>
              Shipping and tax go down. We&apos;ll refund <MoneyText value={refund} />.
            </p>
          ) : (
            <p>Your order total won&apos;t change.</p>
          )}
          {preview.newLatestDelivery && <p>Arrives by {preview.newLatestDelivery}</p>}
          <p className="text-ink-muted">
            {preview.remainingChanges === 1
              ? "You can change the address 1 time for this order."
              : `You can change the address ${preview.remainingChanges ?? 0} times for this order.`}
          </p>
        </div>
      )}
      {error && <p role="alert" className="text-sm text-danger-600">{error}</p>}
      <div className="flex gap-3">
        <Button loading={busy} disabled={!preview?.modifiable} onClick={confirm}>
          Use this address
        </Button>
        <Button variant="secondary" onClick={onClose}>
          Keep current address
        </Button>
      </div>
    </section>
  );
}
