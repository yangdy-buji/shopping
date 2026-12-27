"use client";

import { useTranslations } from "next-intl";
import { BrandIcon, isBrandMethod } from "./brand-icons";

/** 收银台的支付方式（迭代 5 切片 5E）：卡（含 Apple Pay / Google Pay，经 Stripe）、PayPal；中国站 C3-1c 加微信支付、C3-2 加支付宝。 */
export type PayWith = "CARD" | "PAYPAL" | "WECHAT_PAY" | "ALIPAY";

/**
 * 支付方式切换（单选组，键盘可用）；available 缺省为卡与 PayPal。
 * 含微信支付或支付宝时每种方式一张可点的大卡片，只有一种也渲染；其余（美国站）保持小单选项，只有一种时不渲染。
 */
export function MethodTabs({
  value,
  onChange,
  available = ["CARD", "PAYPAL"],
}: {
  value: PayWith;
  onChange: (v: PayWith) => void;
  available?: PayWith[];
}) {
  const t = useTranslations("trade.methodTabs");
  const all: { value: PayWith; label: string }[] = [
    { value: "CARD", label: t("card") },
    // PayPal 是品牌名（不翻译）
    // eslint-disable-next-line i18next/no-literal-string
    { value: "PAYPAL", label: "PayPal" },
    // 支付宝排第一（用户 2026-12-27，cn-#132）；默认选中在收银台与重新支付页
    { value: "ALIPAY", label: t("alipay") },
    { value: "WECHAT_PAY", label: t("wechatPay") },
  ];
  const options = all.filter((o) => available.includes(o.value));
  if (options.some((o) => isBrandMethod(o.value))) {
    return (
      <fieldset data-testid="pay-with">
        <legend className="sr-only">{t("payWith")}</legend>
        <div className="grid gap-3 sm:grid-cols-2">
          {options.map((o) => {
            const selected = value === o.value;
            return (
              <label
                key={o.value}
                className={`flex min-h-16 cursor-pointer items-center gap-3 rounded-[var(--radius-control)] border p-4 ${selected ? "border-brand-600 bg-brand-50" : "border-line-strong bg-surface hover:border-ink-muted"}`}
              >
                {isBrandMethod(o.value) && <BrandIcon method={o.value} />}
                <span className="min-w-0 flex-1 text-base font-semibold">{o.label}</span>
                <input type="radio" name="pay-with" value={o.value} checked={selected} onChange={() => onChange(o.value)} />
              </label>
            );
          })}
        </div>
      </fieldset>
    );
  }
  if (options.length < 2) return null;
  return (
    <fieldset className="flex gap-4" data-testid="pay-with">
      <legend className="sr-only">{t("payWith")}</legend>
      {options.map((o) => (
        <label key={o.value} className="flex items-center gap-2 text-sm">
          <input
            type="radio"
            name="pay-with"
            value={o.value}
            checked={value === o.value}
            onChange={() => onChange(o.value)}
          />
          {o.label}
        </label>
      ))}
    </fieldset>
  );
}

/**
 * 应付 $0.01–$0.49 时卡不可用（银行卡最低扣款 $0.50，变更 iteration-5 #782）：支付区显示说明代替卡表单；PayPal 也不可用时说明无法付款。
 * 选项还在加载时只显示第一句，不提前说 PayPal 不可用。
 */
export function CardMinimumNotice({ paypal, loaded }: { paypal: boolean; loaded: boolean }) {
  const t = useTranslations("trade.methodTabs");
  return (
    <p role="status" className="vs-box p-3 text-sm" data-testid="card-minimum">
      {loaded && !paypal ? t("cardMinimumNoPayPal") : t("cardMinimum")}
    </p>
  );
}
