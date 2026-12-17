"use client";

import { errorMessage, formatMoney, newIdempotencyKey } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { accountApi, type AddressResponse } from "@/lib/account";
import { formatBusinessDate } from "@/lib/format";
import { SITE_CURRENCY, tradeApi, type AddressChangePreview } from "@/lib/trade";
import { MoneyText } from "./parts";
import { useTranslations, useLocale } from "next-intl";
import type { Translator } from "@/i18n/types";
import { formatAddressWithName, isChinaAddress } from "@/lib/address";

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
const REASON_CODES: readonly AddressReasonCode[] = [
  "OUTBOUND",
  "LIMIT_REACHED",
  "FEE_INCREASED",
  "UNDELIVERABLE",
  "AFTERSALE_IN_PROGRESS",
  "DISPUTE_HOLD",
  "NOT_MODIFIABLE",
];

/** 文案在 trade.addressChange.reasons.{码}；未知码按 NOT_MODIFIABLE。 */
function reasonText(code: string | undefined, t: Translator<"trade.addressChange">): string {
  const known = REASON_CODES.find((c) => c === code) ?? "NOT_MODIFIABLE";
  return t(`reasons.${known}`);
}

function line(a: AddressResponse): string {
  const d = a.address;
  if (isChinaAddress(d)) return formatAddressWithName(d);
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
  const locale = useLocale();
  const t = useTranslations("trade.addressChange");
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
      setError(errorMessage(e, t("checkFailed")));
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
        refund ? t("updatedWithRefund", { amount: formatMoney({ amount: refund.amount ?? "0", currency: refund.currency ?? SITE_CURRENCY }, locale) }) : t("updated"),
      );
    } catch (e) {
      key.current = newIdempotencyKey();
      if (challenge.handle(e)) {
        setError(t("challengeRequired"));
        return;
      }
      setError(errorMessage(e, t("changeFailed")));
    } finally {
      setBusy(false);
    }
  };

  const refund = preview?.refundAmount;
  return (
    <section aria-label={t("changeShippingAddress")} className="space-y-3 vs-card p-4">
      <h2 className="font-semibold">{t("changeShippingAddress")}</h2>
      <p className="text-sm text-ink-muted">{t("theNewAddressAppliesTo")}</p>
      {addresses === null && !error && <p className="text-sm">{t("loadingAddresses")}</p>}
      {addresses && addresses.length === 0 && (
        <p className="text-sm">{t.rich("youHaveNoSavedAddresses", { link: (chunks) => <a className="text-brand-600 underline" href="/account/addresses">{chunks}</a> })}
        </p>
      )}
      {/* 单选组用 fieldset + legend 给读屏一个组名（WCAG 1.3.1） */}
      <fieldset>
        <legend className="sr-only">{t("newShippingAddress")}</legend>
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
          {reasonText(preview.reasonCode, t)}
        </p>
      )}
      {preview?.modifiable && (
        <div className="space-y-1 text-sm" data-testid="address-preview">
          {refund && refund.amount !== "0.00" ? (
            <p>{t.rich("shippingAndTaxGoDown", { moneyText: () => <MoneyText value={refund} /> })}</p>
          ) : (
            <p>{t("yourOrderTotalWontChange")}</p>
          )}
          {preview.newLatestDelivery && <p>{t("arrivesBy", { newLatestDelivery: formatBusinessDate(preview.newLatestDelivery, locale, { month: "short", day: "numeric", year: "numeric" }) })}</p>}
          <p className="text-ink-muted">
            {preview.remainingChanges === 1
              ? t("youCanChangeTheAddress")
              : t("remainingChanges", { count: String(preview.remainingChanges ?? 0) })}
          </p>
        </div>
      )}
      {error && <p role="alert" className="text-sm text-danger-600">{error}</p>}
      <div className="flex gap-3">
        {challenge.widget}
        <Button loading={busy} disabled={!preview?.modifiable || (challenge.required && !challenge.token)} onClick={confirm}>{t("useThisAddress")}</Button>
        <Button variant="secondary" onClick={onClose}>{t("keepCurrentAddress")}</Button>
      </div>
    </section>
  );
}
