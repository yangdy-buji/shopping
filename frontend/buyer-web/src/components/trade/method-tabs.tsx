"use client";

/** 收银台的支付方式（迭代 5 切片 5E）：卡（含 Apple Pay / Google Pay，经 Stripe）或 PayPal。 */
export type PayWith = "CARD" | "PAYPAL";

/** 支付方式切换（单选组，键盘可用）。只有后端路由给出 PayPal 时才渲染。 */
export function MethodTabs({ value, onChange }: { value: PayWith; onChange: (v: PayWith) => void }) {
  const options: { value: PayWith; label: string }[] = [
    { value: "CARD", label: "Card" },
    { value: "PAYPAL", label: "PayPal" },
  ];
  return (
    <fieldset className="flex gap-4" data-testid="pay-with">
      <legend className="sr-only">Pay with</legend>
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
