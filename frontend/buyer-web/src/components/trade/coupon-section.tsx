"use client";

import { Button } from "@/components/ui/button";
import { data, findAction, toAction, type Action, type MoneyData, type PageComponent } from "@/lib/trade";
import { MoneyText } from "./parts";
import { useTranslations } from "next-intl";

interface CouponOption {
  couponId: string;
  name: string;
  discount?: MoneyData;
  selected: boolean;
  usable: boolean;
  unusableReason?: string | null;
}

/**
 * 结算页选券（专题“结算页与购物车组件化协议”coupon 组件）：默认自动选最优（AUTO），可改选（APPLY_COUPON / REMOVE_COUPON，置 MANUAL）
 * 或不用券（SET_COUPON_MODE NONE）；不可用的券显示原因。叠加规则与金额由营销计算，这里只展示与发操作。
 */
export function CouponSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.couponSection");
  if (!component) return null;
  const d = data<{ mode?: string; options?: CouponOption[] }>(component);
  const options = d.options ?? [];
  const modeAction = findAction(component, "SET_COUPON_MODE");
  const actionFor = (type: string, id: string) =>
    component.actions?.find((a) => a.type === type && a.fixedParams?.couponId === id);
  return (
    <section aria-labelledby="coupon-heading" className="space-y-3 rounded-lg border border-line p-4">
      <div className="flex items-center justify-between">
        <h2 id="coupon-heading" className="font-semibold">{t("coupons")}</h2>
        {modeAction && (
          <div className="flex gap-2 text-sm">
            {d.mode !== "AUTO" && (
              <Button variant="ghost" onClick={() => apply([toAction(modeAction, { mode: "AUTO" })])}>{t("useBestCoupon")}</Button>
            )}
            {d.mode !== "NONE" && options.some((o) => o.selected) && (
              <Button variant="ghost" onClick={() => apply([toAction(modeAction, { mode: "NONE" })])}>{t("dontUseCoupons")}</Button>
            )}
          </div>
        )}
      </div>
      {options.length === 0 ? (
        <p className="text-sm text-ink-muted">{t("youHaveNoCouponsFor")}</p>
      ) : (
        <ul className="space-y-2">
          {options.map((o) => {
            const applyAction = actionFor("APPLY_COUPON", o.couponId);
            const removeAction = actionFor("REMOVE_COUPON", o.couponId);
            return (
              <li key={o.couponId} className="flex items-center justify-between gap-3 text-sm">
                <label className="flex items-start gap-2">
                  <input
                    type="checkbox"
                    aria-label={o.name}
                    checked={o.selected}
                    disabled={o.selected ? !removeAction : !applyAction || !o.usable}
                    onChange={() => {
                      const a = o.selected ? removeAction : applyAction;
                      if (a) apply([toAction(a)]);
                    }}
                  />
                  <span>
                    <span className="font-medium">{o.name}</span>
                    {o.unusableReason && (
                      <span className={o.usable ? "block text-ink-muted" : "block text-danger-600"}>{o.unusableReason}</span>
                    )}
                  </span>
                </label>
                {o.usable && <MoneyText value={o.discount} negative />}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
