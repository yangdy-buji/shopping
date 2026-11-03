"use client";

import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { accountApi, type AddressResponse } from "@/lib/account";
import { tradeApi, type AddressChangePreview } from "@/lib/trade";
import { MoneyText } from "./parts";

/** 试算不可改原因码（交易 AddressChangePlanner）。 */
export type AddressReasonCode =
  | "OUTBOUND"
  | "LIMIT_REACHED"
  | "FEE_INCREASED"
  | "UNDELIVERABLE"
  | "AFTERSALE_IN_PROGRESS"
  | "DISPUTE_HOLD"
  | "NOT_MODIFIABLE";

/**
 * 不可改原因 → 买家文案（专题“交易状态机与钱货一致性”§8）。
 * LIMIT_REACHED 不写具体次数：上限随 sys_config trade.address-change.max 热调，试算响应不带上限值；
 * 精确文案由后端给出（订单详情 MODIFY_ADDRESS 的不可用原因、确认时 TRADE_ADDRESS_CHANGE_LIMIT 的 message），
 * 试算命中上限时通知父组件刷新订单以展示后端文案。
 */
export const ADDRESS_REASON_TEXT: Record<AddressReasonCode, string> = {
  OUTBOUND: "Your package has already shipped. Contact the carrier to redirect it, or contact customer service.",
  LIMIT_REACHED: "You've reached the maximum number of address changes for this order.",
  FEE_INCREASED: "This change would increase your order total. You can cancel for free and place a new order.",
  UNDELIVERABLE: "We can't ship this order to that address.",
  AFTERSALE_IN_PROGRESS: "A cancellation or return is already in progress for this order.",
  DISPUTE_HOLD: "This order is under a payment dispute.",
  NOT_MODIFIABLE: "The shipping address can't be changed for this order.",
};

function reasonText(code: string | undefined): string {
  return code && code in ADDRESS_REASON_TEXT
    ? ADDRESS_REASON_TEXT[code as AddressReasonCode]
    : ADDRESS_REASON_TEXT.NOT_MODIFIABLE;
}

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
  onLimitReached,
}: {
  parentOrderNo: string;
  onDone: (message: string) => void;
  onClose: () => void;
  /** 试算返回 LIMIT_REACHED（页面加载后次数已用完）：父组件刷新订单，展示后端按配置生成的不可用原因 */
  onLimitReached?: () => void;
}) {
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [preview, setPreview] = useState<AddressChangePreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const key = useRef(newIdempotencyKey());
  // 改地址风控 CHALLENGE（启用人机验证时）：完成挑战后带令牌重试（设计变更 iteration-4 #300）
  const challenge = useChallenge();
  /** 试算请求序号：连续点选地址时只采用最后一次的结果，避免先发后到的试算覆盖当前选择（退款额与按钮可用性） */
  const previewSeq = useRef(0);

  useEffect(() => {
    accountApi.addresses().then(setAddresses, () => setError("We couldn't load your addresses."));
  }, []);

  const choose = async (id: string) => {
    const seq = ++previewSeq.current;
    setSelected(id);
    setPreview(null);
    setError(null);
    try {
      const p = await tradeApi.previewAddressChange(parentOrderNo, id);
      if (seq !== previewSeq.current) return;
      setPreview(p);
      if (p.reasonCode === "LIMIT_REACHED") onLimitReached?.();
    } catch (e) {
      if (seq !== previewSeq.current) return;
      setError(errorMessage(e, "We couldn't check this address."));
    }
  };

  const confirm = async () => {
    if (!selected || !preview) return;
    setBusy(true);
    setError(null);
    try {
      const r = await tradeApi.changeAddress(parentOrderNo, selected, preview.addressVersion ?? 1, key.current, challenge.token);
      challenge.reset();
      const refund = r.refundAmount?.amount && r.refundAmount.amount !== "0.00" ? r.refundAmount : null;
      onDone(
        refund
          ? `Shipping address updated. We're refunding $${refund.amount} to your original payment method.`
          : "Shipping address updated.",
      );
    } catch (e) {
      key.current = newIdempotencyKey();
      if (challenge.handle(e)) {
        setError("Please complete the security check, then confirm again.");
        return;
      }
      setError(errorMessage(e, "We couldn't change the address."));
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
      {/* 单选组用 fieldset + legend 给读屏一个组名（WCAG 1.3.1） */}
      <fieldset>
        <legend className="sr-only">New shipping address</legend>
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
      </fieldset>
      {preview && !preview.modifiable && (
        <p role="alert" className="text-sm text-danger-600">
          {reasonText(preview.reasonCode)}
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
        {challenge.widget}
        <Button loading={busy} disabled={!preview?.modifiable || (challenge.required && !challenge.token)} onClick={confirm}>
          Use this address
        </Button>
        <Button variant="secondary" onClick={onClose}>
          Keep current address
        </Button>
      </div>
    </section>
  );
}
