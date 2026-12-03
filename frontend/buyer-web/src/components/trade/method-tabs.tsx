"use client";

import { useTranslations } from "next-intl";
/** 收银台的支付方式（迭代 5 切片 5E）：卡（含 Apple Pay / Google Pay，经 Stripe）、PayPal；中国站 C3-1c 加微信支付、C3-2 加支付宝。 */
export type PayWith = "CARD" | "PAYPAL" | "WECHAT_PAY" | "ALIPAY";

/** 支付方式切换（单选组，键盘可用）。只有后端路由给出多于一种方式时才渲染；available 缺省为卡与 PayPal。 */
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
    { value: "WECHAT_PAY", label: t("wechatPay") },
    { value: "ALIPAY", label: t("alipay") },
  ];
  const options = all.filter((o) => available.includes(o.value));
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
    <p role="status" className="rounded border border-line p-3 text-sm" data-testid="card-minimum">
      {loaded && !paypal ? t("cardMinimumNoPayPal") : t("cardMinimum")}
    </p>
  );
}
