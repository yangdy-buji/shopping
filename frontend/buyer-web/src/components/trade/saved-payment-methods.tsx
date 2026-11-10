"use client";

import { useEffect, useState } from "react";
import { cardLabel, expiryLabel, paymentMethodApi, type SavedPaymentMethod } from "@/lib/payment-methods";
import { useTranslations } from "next-intl";

/** 结算页的支付方式选择：savedMethodId 为空 = 新卡（saveCard 表示勾选“保存此卡”）。 */
export interface PaymentChoice {
  savedMethodId: string | null;
  saveCard: boolean;
}

export const NEW_CARD: PaymentChoice = { savedMethodId: null, saveCard: false };

/** 提交订单的 paymentMethod 字段：已保存的卡不需要确认令牌。 */
export function paymentMethodBody(choice: PaymentChoice, confirmationRef?: string) {
  return choice.savedMethodId
    ? { methodType: "CARD", savedMethodId: choice.savedMethodId }
    : { methodType: "CARD", confirmationRef, ...(choice.saveCard ? { savePaymentMethod: true } : {}) };
}

/**
 * 已保存的卡（支付“一次性购买的已保存支付方式（G5）”，切片 P A28）：有已保存的卡时默认选中默认卡，可改为“Use a new card”；
 * 新卡时提供“Save this card for future purchases”（勾选后支付以 setup_future_usage = on_session 创建）。列表加载失败按没有已保存的卡处理。
 */
export function SavedPaymentPicker({ value, onChange }: { value: PaymentChoice; onChange: (c: PaymentChoice) => void }) {
  const tpm = useTranslations("lib.paymentMethods");
  const t = useTranslations("trade.savedPaymentMethods");
  const [methods, setMethods] = useState<SavedPaymentMethod[] | null>(null);

  useEffect(() => {
    let live = true;
    paymentMethodApi.list().then(
      (list) => {
        if (!live) return;
        setMethods(list);
        const preferred = list.find((m) => m.isDefault) ?? list[0];
        if (preferred?.id) onChange({ savedMethodId: preferred.id, saveCard: false });
      },
      () => live && setMethods([]),
    );
    return () => {
      live = false;
    };
    // 只在挂载时选默认卡；之后由买家选择
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  if (!methods) return null;
  return (
    <div className="space-y-2" data-testid="saved-payment-picker">
      {methods.length > 0 && (
        <fieldset className="space-y-2">
          <legend className="text-sm font-medium">{t("savedCards")}</legend>
          {methods.map((m) => (
            <label key={m.id} className="flex items-center gap-2 text-sm">
              <input
                type="radio"
                name="payment-choice"
                checked={value.savedMethodId === m.id}
                onChange={() => onChange({ savedMethodId: m.id ?? null, saveCard: false })}
              />
              <span>{cardLabel(m, tpm)}</span>
              <span className="text-ink-muted">{expiryLabel(m, tpm)}</span>
            </label>
          ))}
          <label className="flex items-center gap-2 text-sm">
            <input
              type="radio"
              name="payment-choice"
              checked={value.savedMethodId === null}
              onChange={() => onChange({ savedMethodId: null, saveCard: false })}
            />
            <span>{t("useANewCard")}</span>
          </label>
        </fieldset>
      )}
      {value.savedMethodId === null && (
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            checked={value.saveCard}
            onChange={(e) => onChange({ savedMethodId: null, saveCard: e.target.checked })}
          />
          <span>{t("saveThisCardForFuture")}</span>
        </label>
      )}
    </div>
  );
}
