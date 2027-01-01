"use client";

import { useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { data, findAction, toAction, type Action, type MoneyData, type PageComponent } from "@/lib/trade";
import { InstantSummary, MarkLocation, type InstantData } from "./instant-option";
import { MoneyText } from "./parts";
import { StorePlace } from "./store-place";
import { dayNameOf, hoursText } from "@/lib/opening-hours";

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
  /** 现在付款的话可以自己取消到什么时候；没有截单限制时没有 */
  cancelUntil?: string;
  selfMaxAmount?: MoneyData;
  note?: string;
  /** 地图坐标（gcj02）与门店照片，cn-#151 */
  longitude?: string;
  latitude?: string;
  photos?: string[];
}

type Mode = "DELIVERY" | "PICKUP" | "INSTANT";

interface FulfillModeData {
  mode: Mode;
  pickupAvailable: boolean;
  /** 有商品只能到店自提（生鲜，cn-#147）：没有快递可选。 */
  pickupOnly?: boolean;
  reason?: string;
  selfService?: boolean;
  contactName?: string;
  contactPhone?: string;
  store?: PickupStore;
  /** 同城即时配送（cn-#170）；没有开通的门店时没有 */
  instant?: InstantData;
}


/**
 * 快递配送 / 即时配送（cn-#170）/ 到店自提（cn-#144）：后端没给这个组件时不出现，一律快递。选自提后显示门店与取货人。
 * address 为结算页的收货地址组件：地址没标地图位置时在这里补标，再重选一次地址重算。
 */
export function FulfillModeSection({
  component,
  address,
  apply,
}: {
  component: PageComponent | undefined;
  address?: PageComponent;
  apply: (a: Action[]) => Promise<unknown>;
}) {
  const t = useTranslations("trade.fulfillMode");
  if (!component) return null;
  const d = data<FulfillModeData>(component);
  const action = findAction(component, "SET_FULFILL_MODE");
  const contact = findAction(component, "SET_PICKUP_CONTACT");
  const pickup = d.mode === "PICKUP";
  const modes: Mode[] = d.pickupOnly
    ? ["PICKUP"]
    : ["DELIVERY", ...(d.instant ? (["INSTANT"] as const) : []), ...(d.store || d.reason ? (["PICKUP"] as const) : [])];
  const available: Record<Mode, boolean> = { DELIVERY: true, PICKUP: d.pickupAvailable, INSTANT: !!d.instant?.available };
  const label: Record<Mode, string> = { DELIVERY: t("delivery"), PICKUP: t("pickup"), INSTANT: t("instant") };
  const setAddress = findAction(address, "SET_ADDRESS");
  const addressId = address && data<{ addressId?: string }>(address).addressId;
  return (
    <section aria-labelledby="fulfill-mode-heading" className="space-y-3 vs-card p-4 md:p-6">
      <h2 id="fulfill-mode-heading" className="text-lg font-bold">{t("title")}</h2>
      <div className="grid gap-2 sm:grid-cols-2" role="radiogroup" aria-labelledby="fulfill-mode-heading">
        {modes.map((mode) => {
          const selected = d.mode === mode;
          const disabled = !action?.enabled || (!selected && !available[mode]);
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
                <span className="block text-[15px] font-semibold">{label[mode]}</span>
                {mode === "INSTANT" && d.instant && <InstantSummary d={d.instant} />}
                {mode === "PICKUP" && (
                  <span className="block text-ink-muted">{d.reason ?? (d.store ? t("freeAt", { store: d.store.name }) : "")}</span>
                )}
              </span>
            </label>
          );
        })}
      </div>
      {d.instant?.reasonCode === "NO_LOCATION" && !pickup && setAddress && addressId && (
        <MarkLocation addressId={addressId} onMarked={() => apply([toAction(setAddress, { addressId })])} />
      )}
      {d.pickupOnly && <p className="text-sm text-ink-muted">{t("pickupOnly")}</p>}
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
  const dayName = dayNameOf(locale);
  const at = (v: string | undefined) =>
    v &&
    new Date(v).toLocaleString(locale, { month: "long", day: "numeric", weekday: "short", hour: "2-digit", minute: "2-digit", hour12: false, timeZone });
  const ready = at(store.readyAt);
  const cancelUntil = at(store.cancelUntil);
  return (
    <div className="space-y-1 text-sm" data-testid="pickup-store">
      <p className="text-[15px] font-semibold">{store.name}</p>
      <p>{address}</p>
      <StorePlace name={store.name} address={address} longitude={store.longitude} latitude={store.latitude} photos={store.photos} />
      {store.phone && <p>{t("phone")} <a className="text-brand-600 underline" href={`tel:${store.phone}`}>{store.phone}</a></p>}
      {hoursText(store.businessHours, dayName, t("to")).map((h) => (
        <p key={h} className="text-ink-muted">{h}</p>
      ))}
      {ready && <p className="font-medium">{t("readyAt", { time: ready })}</p>}
      {cancelUntil && <p className="text-ink-muted">{t("cancelUntil", { time: cancelUntil })}</p>}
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
