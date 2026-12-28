"use client";

import { useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { data, findAction, toAction, type Action, type MoneyData, type PageComponent } from "@/lib/trade";
import { MoneyText } from "./parts";

interface PickupStore {
  storeId: string;
  name: string;
  state?: string;
  city?: string;
  district?: string;
  line1?: string;
  phone?: string;
  businessHours?: Record<string, string[]>;
  readyAt?: string;
  selfMaxAmount?: MoneyData;
  note?: string;
}

interface FulfillModeData {
  mode: "DELIVERY" | "PICKUP";
  pickupAvailable: boolean;
  reason?: string;
  selfService?: boolean;
  contactName?: string;
  contactPhone?: string;
  store?: PickupStore;
}

const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"];

/** 营业时间按相同时段合并相邻的星期：周一至周五 09:00-18:00。没有时段的日子不列（休息）。 */
export function hoursText(hours: Record<string, string[]> | undefined, dayName: (day: number) => string, to: string): string[] {
  const out: string[] = [];
  let from = 0;
  const key = (i: number) => (hours?.[DAYS[i]!] ?? []).join(" ");
  for (let i = 1; i <= DAYS.length; i++) {
    if (i < DAYS.length && key(i) === key(from)) continue;
    if (key(from)) out.push(`${dayName(from)}${i - 1 > from ? `${to}${dayName(i - 1)}` : ""} ${key(from)}`);
    from = i;
  }
  return out;
}

/** 快递配送 / 到店自提（cn-#144）：后端没给这个组件时不出现，一律快递。选自提后显示门店与取货人。 */
export function FulfillModeSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.fulfillMode");
  if (!component) return null;
  const d = data<FulfillModeData>(component);
  const action = findAction(component, "SET_FULFILL_MODE");
  const contact = findAction(component, "SET_PICKUP_CONTACT");
  const pickup = d.mode === "PICKUP";
  return (
    <section aria-labelledby="fulfill-mode-heading" className="space-y-3 vs-card p-4 md:p-6">
      <h2 id="fulfill-mode-heading" className="text-lg font-bold">{t("title")}</h2>
      <div className="grid gap-2 sm:grid-cols-2" role="radiogroup" aria-labelledby="fulfill-mode-heading">
        {(["DELIVERY", "PICKUP"] as const).map((mode) => {
          const selected = d.mode === mode;
          const disabled = !action?.enabled || (mode === "PICKUP" && !selected && !d.pickupAvailable);
          return (
            <label
              key={mode}
              className={`flex items-start gap-3 rounded-[var(--radius-control)] border p-3.5 ${selected ? "border-brand-600 bg-brand-50" : "border-line-strong bg-surface"} ${disabled ? "cursor-not-allowed" : "cursor-pointer hover:border-ink-muted"}`}
            >
              <input
                type="radio"
                className="mt-0.5"
                name="fulfill-mode"
                value={mode}
                checked={selected}
                disabled={disabled}
                onChange={() => action && apply([toAction(action, { mode, ...(mode === "PICKUP" && d.store ? { storeId: d.store.storeId } : {}) })])}
              />
              <span className="min-w-0 flex-1 text-sm">
                <span className="block text-[15px] font-semibold">{mode === "PICKUP" ? t("pickup") : t("delivery")}</span>
                {mode === "PICKUP" && (
                  <span className="block text-ink-muted">{d.reason ?? (d.store ? t("freeAt", { store: d.store.name }) : "")}</span>
                )}
              </span>
            </label>
          );
        })}
      </div>
      {pickup && d.store && <StoreInfo store={d.store} selfService={!!d.selfService} />}
      {pickup && contact && (
        <PickupContact
          key={`${d.contactName ?? ""}|${d.contactPhone ?? ""}`}
          name={d.contactName ?? ""}
          phone={d.contactPhone ?? ""}
          onSave={(contactName, contactPhone) => apply([toAction(contact, { contactName, contactPhone })])}
        />
      )}
    </section>
  );
}

function StoreInfo({ store, selfService }: { store: PickupStore; selfService: boolean }) {
  const t = useTranslations("trade.fulfillMode");
  const locale = useLocale();
  const { businessZone: timeZone } = useSiteParams();
  const address = [store.state, store.city === store.state ? undefined : store.city, store.district, store.line1].filter(Boolean).join("");
  // 2024-01-01 是周一
  const dayName = (i: number) => new Date(Date.UTC(2024, 0, 1 + i)).toLocaleDateString(locale, { weekday: "short", timeZone: "UTC" });
  const ready =
    store.readyAt &&
    new Date(store.readyAt).toLocaleString(locale, { month: "long", day: "numeric", weekday: "short", hour: "2-digit", minute: "2-digit", hour12: false, timeZone });
  return (
    <div className="space-y-1 text-sm" data-testid="pickup-store">
      <p className="text-[15px] font-semibold">{store.name}</p>
      <p>{address}</p>
      {store.phone && <p>{t("phone")} <a className="text-brand-600 underline" href={`tel:${store.phone}`}>{store.phone}</a></p>}
      {hoursText(store.businessHours, dayName, t("to")).map((h) => (
        <p key={h} className="text-ink-muted">{h}</p>
      ))}
      {ready && <p className="font-medium">{t("readyAt", { time: ready })}</p>}
      <p className="text-ink-muted">
        {selfService ? t("selfService") : store.selfMaxAmount ? t.rich("staffOnlyOver", { money: () => <MoneyText value={store.selfMaxAmount} /> }) : t("staffOnly")}
      </p>
      {store.note && <p className="text-ink-muted">{store.note}</p>}
    </div>
  );
}

/** 取货人：两项都填好并离开输入框时保存；手机号格式与后端一致。 */
function PickupContact({ name, phone, onSave }: { name: string; phone: string; onSave: (name: string, phone: string) => Promise<unknown> }) {
  const t = useTranslations("trade.fulfillMode");
  const [n, setN] = useState(name);
  const [p, setP] = useState(phone);
  const [touched, setTouched] = useState(false);
  const phoneOk = /^(\+?86)?1\d{10}$/.test(p.replace(/[\s-]/g, ""));
  const save = () => {
    if (n.trim() && phoneOk && (n.trim() !== name || p.trim() !== phone)) void onSave(n.trim(), p.trim());
  };
  return (
    <div className="space-y-2 border-t border-line pt-3">
      <div className="grid gap-3 sm:grid-cols-2">
        <label className="block text-sm">
          <span className="font-medium text-ink-muted">{t("contactName")}</span>
          <input className="mt-1 w-full vs-field" autoComplete="name" maxLength={32} value={n} onChange={(e) => setN(e.target.value)} onBlur={save} />
        </label>
        <label className="block text-sm">
          <span className="font-medium text-ink-muted">{t("contactPhone")}</span>
          <input
            className="mt-1 w-full vs-field"
            type="tel"
            autoComplete="tel"
            maxLength={20}
            value={p}
            aria-invalid={touched && !phoneOk}
            onChange={(e) => setP(e.target.value)}
            onBlur={() => {
              setTouched(true);
              save();
            }}
          />
        </label>
      </div>
      {touched && !phoneOk && <p role="alert" className="text-sm text-danger-600">{t("phoneInvalid")}</p>}
      <p className="text-xs text-ink-muted">{t("contactHint")}</p>
    </div>
  );
}
