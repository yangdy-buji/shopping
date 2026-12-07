"use client";

import { formatMoney } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { SITE_CURRENCY, type MoneyData, type PageMessage } from "@/lib/trade";
import { useTranslations, useLocale } from "next-intl";

export function MoneyText({ value, negative = false }: { value: { amount?: string; currency?: string } | null | undefined; negative?: boolean }) {
  const locale = useLocale();
  const t = useTranslations("trade.parts");
  if (!value?.amount) return <span>—</span>;
  const text = formatMoney({ amount: value.amount, currency: value.currency ?? SITE_CURRENCY }, locale);
  return <span>{negative && value.amount !== "0.00" ? t("negativeAmount", { amount: text }) : text}</span>;
}

/**
 * 数量步进器：连点只发最后一次（300 毫秒防抖）；max 为可售量与限购剩余取小。
 */
export function QuantityStepper({
  value,
  max,
  disabled,
  label,
  onChange,
}: {
  value: number;
  max?: number;
  disabled?: boolean;
  label: string;
  onChange: (next: number) => void;
}) {
  const t = useTranslations("trade.parts");
  const [local, setLocal] = useState(value);
  const [synced, setSynced] = useState(value);
  if (synced !== value) {
    // 服务端结果变化（如被截断到上限）时跟随
    setSynced(value);
    setLocal(value);
  }
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  const change = (next: number) => {
    const bounded = Math.max(1, max !== undefined ? Math.min(next, Math.max(max, 1)) : next);
    setLocal(bounded);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      if (bounded !== value) onChange(bounded);
    }, 300);
  };
  return (
    <div className="inline-flex h-11 items-center rounded-full border border-line-strong bg-surface" role="group" aria-label={label}>
      <button
        type="button"
        className="flex h-11 w-11 items-center justify-center rounded-full text-lg text-ink hover:bg-brand-50 hover:text-brand-700 disabled:cursor-not-allowed disabled:text-line-strong disabled:hover:bg-transparent"
        aria-label={t("decreaseQuantity")}
        disabled={disabled || local <= 1}
        onClick={() => change(local - 1)}
      >
        −
      </button>
      <span className="min-w-8 text-center font-semibold tabular-nums" aria-live="polite" data-testid="qty">
        {local}
      </span>
      <button
        type="button"
        className="flex h-11 w-11 items-center justify-center rounded-full text-lg text-ink hover:bg-brand-50 hover:text-brand-700 disabled:cursor-not-allowed disabled:text-line-strong disabled:hover:bg-transparent"
        aria-label={t("increaseQuantity")}
        disabled={disabled || (max !== undefined && local >= max)}
        onClick={() => change(local + 1)}
      >
        +
      </button>
    </div>
  );
}

/** 页面或组件的提示（被系统调整的行、价格变化、阻断原因）。 */
export function Messages({ messages }: { messages: PageMessage[] }) {
  if (messages.length === 0) return null;
  return (
    <ul className="space-y-1">
      {messages.map((m, i) => (
        // 列表项保留 listitem 语义，播报角色放在内层（li 上加 role 会让 ul 失去合法子元素，axe list）
        <li
          key={`${m.code}-${i}`}
          className={m.level === "BLOCK" ? "text-sm text-danger-600" : m.level === "WARN" ? "text-sm text-warning-700" : "text-sm text-ink-muted"}
        >
          <span role={m.level === "BLOCK" ? "alert" : "status"}>{m.text}</span>
        </li>
      ))}
    </ul>
  );
}
