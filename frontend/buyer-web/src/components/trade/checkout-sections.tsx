"use client";

import { SelfOperatedTag } from "@/components/product/self-operated-tag";
import Link from "next/link";
import { lineAttrText } from "@/lib/trade";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { AddressForm, useEmptyAddress } from "@/components/account/address-form";
import { formatAddressWithName, isChinaAddress } from "@/lib/address";
import { accountApi, type AddressResponse } from "@/lib/account";
import { rememberDeliveryZip } from "@/lib/delivery-zip";
import { dayRange, isSfEstimate } from "@/lib/delivery-range";
import { rememberShipRegion } from "@/lib/ship-region";
import {
  children,
  data,
  findAction,
  messagesFor,
  toAction,
  type Action,
  type MoneyData,
  type PageComponent,
  type PageView,
  type PromoHintData,
  qualifyingItemsHref,
} from "@/lib/trade";
import { useSiteCountry } from "@/components/site/site-params";
import { NoteField } from "./cart-view";
import { LineAttrEditor, type AttrChoice } from "./line-attr-editor";
import { Messages, MoneyText, QuantityStepper } from "./parts";
import { useLocale, useTranslations } from "next-intl";
import { SizedImage } from "@/components/ui/sized-image";

/** 结算页的金额行、地址、分组、配送方式、优惠与赠品分区（从 checkout-view 拆出）。 */
export function Row({ label, value, negative = false }: { label: string; value?: MoneyData; negative?: boolean }) {
  return (
    <div className="flex justify-between">
      <dt>{label}</dt>
      <dd><MoneyText value={value} negative={negative} /></dd>
    </div>
  );
}

export function AddressSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [addresses, setAddresses] = useState<AddressResponse[] | null>(null);
  const [adding, setAdding] = useState(false);
  const action = findAction(component, "SET_ADDRESS");
  const d = data<{ addressId?: string; shipTo?: { name?: string; line1?: string; line2?: string; city?: string; state?: string; zip?: string; country?: string; district?: string } }>(component);
  useEffect(() => {
    accountApi.addresses().then(setAddresses, () => setAddresses([]));
  }, []);
  // 选定的美国收货地址同步到顶栏 “Deliver to”
  const shipZip = d.shipTo && d.shipTo.country !== "CN" ? d.shipTo.zip : undefined;
  useEffect(() => rememberDeliveryZip(shipZip), [shipZip]);
  // 中国站同步收货省份，商品页与购物车按它显示运费与送达（cn-#99）
  const shipRegion = d.addressId ? addresses?.find((a) => a.id === d.addressId)?.address?.regionCode : undefined;
  useEffect(() => rememberShipRegion(shipRegion), [shipRegion]);
  return (
    <section aria-labelledby="address-heading" className="space-y-3 vs-card p-4 md:p-6">
      <h2 id="address-heading" className="text-lg font-bold">{t("shippingAddress")}</h2>
      {d.shipTo ? (
        <p className="text-[15px] font-medium leading-relaxed" data-testid="ship-to">
          {d.shipTo.country === "CN"
            ? formatAddressWithName({ ...d.shipTo, receiverName: d.shipTo.name, region: d.shipTo.state, postalCode: d.shipTo.zip })
            : `${d.shipTo.name}, ${d.shipTo.line1}, ${d.shipTo.city}, ${d.shipTo.state} ${d.shipTo.zip}`}
        </p>
      ) : (
        <p className="text-sm text-danger-600">{t("pleaseAddAShippingAddress")}</p>
      )}
      {/* 只有一个地址且已选中时不再重复显示下拉框（走查 2026-12-06：同一地址上下出现两遍） */}
      {action && addresses && addresses.length > 0 && !(addresses.length === 1 && String(addresses[0]?.id) === String(d.addressId ?? "")) && (
        <label className="block text-sm">
          <span className="font-medium text-ink-muted">{t("shipTo")}</span>
          <select
            className="mt-1 w-full vs-field"
            value={d.addressId ?? ""}
            onChange={(e) => apply([toAction(action, { addressId: e.target.value })])}
          >
            <option value="" disabled>{t("chooseAnAddress")}</option>
            {addresses.map((a) => (
              <option key={a.id} value={a.id}>
                {isChinaAddress(a.address) ? formatAddressWithName(a.address) : `${a.address?.receiverName}, ${a.address?.line1}, ${a.address?.city} ${a.address?.region}`}
              </option>
            ))}
          </select>
        </label>
      )}
      {adding ? (
        <NewAddress
          onCancel={() => setAdding(false)}
          onSaved={(a) => {
            setAddresses((prev) => [...(prev ?? []), a]);
            setAdding(false);
            if (action) apply([toAction(action, { addressId: a.id })]);
          }}
        />
      ) : (
        <Button variant="secondary" onClick={() => setAdding(true)}>{t("addANewAddress")}</Button>
      )}
    </section>
  );
}

/** 结算页新增地址：与地址簿同一校验流程（标准化建议 / 保持原样，变更 iteration-5 #735，UAT E12）。 */
export function NewAddress({ onSaved, onCancel }: { onSaved: (a: AddressResponse) => void; onCancel: () => void }) {
  const t = useTranslations("trade.checkoutView");
  const empty = useEmptyAddress();
  return (
    <AddressForm
      initial={empty}
      ariaLabel={t("addANewAddress")}
      onSave={async (address, verified) => onSaved(await accountApi.createAddress(address, verified, false))}
      onCancel={onCancel}
    />
  );
}

export function GroupSection({
  page,
  group,
  index,
  total,
  apply,
  pickup = false,
}: {
  page: PageView;
  group: PageComponent;
  index: number;
  total: number;
  apply: (a: Action[]) => Promise<unknown>;
  /** 到店自提（cn-#144）：不显示发货方与配送备注 */
  pickup?: boolean;
}) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{
    shopName?: string;
    selfOperated?: boolean;
    warehouseDisplayName?: string;
    deliveryBy?: string;
    groupKey: string;
    promotionHints?: PromoHintData[];
  }>(group);
  // 包邮凑单提示（CONFIRM 才算运费优惠，文案已按页面语言解析，变更 iteration-5 #544）
  const hints = (d.promotionHints ?? []).filter((h) => h.text);
  const items = children(page, group.id ?? "");
  const lines = items.filter((c) => c.type === "line");
  const shipping = items.find((c) => c.type === "shipping");
  const note = items.find((c) => c.id?.startsWith("note:"));
  const undeliverable = useSiteCountry() === "CN" && isUndeliverable(page);
  return (
    <section className="space-y-3 vs-card p-4 md:p-6" aria-label={t("shipmentOf", { index: String(index), total: String(total) })}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 className="text-lg font-bold">
          {total > 1 ? t("shipmentOf", { index: String(index), total: String(total) }) : t("items")} · {d.shopName ?? t("storeName")} <SelfOperatedTag show={d.selfOperated} />
        </h2>
        {!pickup && (
          <span className="text-sm text-ink-muted">
            {d.deliveryBy === "SELLER" ? t("shippedBySeller") : t("shippedByVsMall")}
            {d.warehouseDisplayName ? ` · ${d.warehouseDisplayName}` : ""}
          </span>
        )}
      </div>
      {hints.map((h) => (
        <p key={h.text} className="rounded-[var(--radius-control)] bg-brand-50 px-4 py-2.5 text-sm font-medium" data-testid="shipping-hint">
          {h.text}{" "}
          {/* 有活动 id 时直达活动商品（变更 iteration-5 #760），旧报价没有 id 时回购物车 */}
          <Link className="text-brand-600 underline" href={qualifyingItemsHref(h) ?? "/cart"}>
            {qualifyingItemsHref(h) ? t("shopQualifyingItems") : t("addItems")}
          </Link>
        </p>
      ))}
      {lines.map((l) => (
        <CheckoutLine key={l.id} page={page} line={l} apply={apply} />
      ))}
      {/* 还没有收货地址时运费未算出，不显示 $0.00（买家自测 2026-12-18：汇总写“填地址后计算”，配送方式却显示 $0.00） */}
      {shipping && <ShippingChoice component={shipping} apply={apply} priced={!undeliverable && (!!data<{ shipTo?: unknown }>(page.components?.["address"]).shipTo || !page.components?.["address"])} />}
      {!pickup && note && findAction(note, "SET_FIELD") && (
        <NoteField label={t("deliveryNote")} initial="" onSave={(value) => apply([toAction(findAction(note, "SET_FIELD")!, { value })])} />
      )}
    </section>
  );
}

export function CheckoutLine({ page, line, apply }: { page: PageView; line: PageComponent; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{ lineKey: string; title?: string; image?: string; saleAttrs?: string[]; extAttrs?: Record<string, string>; attrOptions?: AttrChoice[]; unresolvedAttrs?: string[]; quantity: string; unitPrice?: MoneyData; itemAmount?: MoneyData; payAmount?: MoneyData; maxPurchasable?: string; returnable?: boolean; qualityHours?: number }>(line);
  const qty = findAction(line, "CHANGE_QTY");
  const remove = findAction(line, "REMOVE_LINE");
  const attrs = findAction(line, "CHANGE_LINE_ATTRS");
  return (
    <div className="flex gap-3 border-t border-line pt-4 md:gap-4">
      {d.image && <SizedImage use="thumb" src={d.image} alt="" width={80} height={80} className="h-20 w-20 shrink-0 rounded-[var(--radius-control)] bg-line object-cover" />}
      <div className="min-w-0 flex-1 space-y-1">
        <p className="font-medium">{d.title}</p>
        {d.saleAttrs && d.saleAttrs.length > 0 && <p className="text-sm text-ink-muted">{d.saleAttrs.join(" · ")}</p>}
        {lineAttrText(d.extAttrs) && <p className="text-sm text-ink-muted">{lineAttrText(d.extAttrs)}</p>}
        {/* 商品不支持无理由退货时在结算页明示（中国站“不支持七天无理由”，C4-2c，cn-#45） */}
        {d.returnable === false && (
          <p className="text-sm font-medium text-ink" data-testid="line-not-returnable">
            {d.qualityHours ? t("freshReturn", { hours: String(d.qualityHours) }) : t("notReturnable")}
          </p>
        )}
        <p className="text-sm">
          {t.rich("each", { moneyText: () => <MoneyText value={d.unitPrice} /> })}</p>
        {attrs && (
          <LineAttrEditor
            key={JSON.stringify(d.extAttrs ?? {})}
            title={d.title}
            options={d.attrOptions}
            values={d.extAttrs}
            unresolved={d.unresolvedAttrs}
            onSave={(extAttrs) => apply([toAction(attrs, { extAttrs })])}
          />
        )}
        <Messages messages={messagesFor(page, line.id ?? "")} />
        <div className="flex items-center gap-3">
          {qty && (
            <QuantityStepper
              label={t("quantityFor", { title: d.title ?? "" })}
              value={Number.parseInt(d.quantity, 10)}
              max={d.maxPurchasable ? Number.parseInt(d.maxPurchasable, 10) : undefined}
              onChange={(n) => apply([toAction(qty, { quantity: String(n) })])}
            />
          )}
          {remove && (
            <Button variant="ghost" disabled={!remove.enabled} title={remove.disabledReason} onClick={() => apply([toAction(remove)])}>{t("remove")}</Button>
          )}
        </div>
      </div>
      {/* 行展示税前金额（单价 × 数量）；运费、优惠、税在订单摘要（变更 iteration-5 #698） */}
      <p className="shrink-0 text-base font-bold"><MoneyText value={d.itemAmount ?? d.payAmount} /></p>
    </div>
  );
}

/** 业务日（yyyy-MM-dd）显示成 “Fri, Dec 11”；按 UTC 解析，避免浏览器时区把日期挪一天。解析不了时原样返回。 */
export function shortDate(day: string, locale: string): string {
  const [y, m, dd] = day.split("-").map(Number);
  if (!y || !m || !dd) return day;
  const d = new Date(Date.UTC(y, m - 1, dd));
  return d.toLocaleDateString(locale, { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" });
}

/** 收货地址不在配送范围：后端把运费记 0 并给阻断提示，页面不能把它显示成 0 元运费和预计送达（变更 cn-#125）。 */
export function isUndeliverable(page: PageView): boolean {
  return (page.messages ?? []).some((m) => m.code === "UNDELIVERABLE" && m.level === "BLOCK");
}

export function ShippingChoice({ component, apply, priced = true }: { component: PageComponent; apply: (a: Action[]) => Promise<unknown>; priced?: boolean }) {
  const t = useTranslations("trade.checkoutView");
  const d = data<{ options?: string[]; method?: string; freight?: MoneyData; estimate?: { earliest: string; latest: string; carrierCode?: string } }>(component);
  const action = findAction(component, "SET_SHIPPING");
  const locale = useLocale();
  return (
    <fieldset className="space-y-2 text-sm">
      <legend className="pb-1 text-[15px] font-semibold">{t("shippingMethod")}</legend>
      {/* 每种配送方式一张可点的卡片；选中的那张显示运费与预计送达（后端只给当前所选方式的运费与时效） */}
      <div className="grid gap-2 sm:grid-cols-2">
        {(d.options ?? []).map((o) => {
          const selected = d.method === o;
          return (
            <label
              key={o}
              className={`flex cursor-pointer items-start gap-3 rounded-[var(--radius-control)] border p-3.5 ${selected ? "border-brand-600 bg-brand-50" : "border-line-strong bg-surface hover:border-ink-muted"}`}
            >
              <input
                type="radio"
                className="mt-0.5"
                name={component.id}
                value={o}
                checked={selected}
                disabled={!action}
                onChange={() => action && apply([toAction(action, { method: o })])}
              />
              <span className="min-w-0 flex-1">
                <span className="block text-[15px] font-semibold">{o === "EXPEDITED" ? t("expedited") : t("standard")}</span>
                {selected && priced && d.estimate && (
                  <span className="block text-ink-muted">{isSfEstimate(d.estimate.carrierCode) ? t("sfArrives", { date: dayRange(d.estimate.earliest, d.estimate.latest, locale) }) : t("arrives", { earliest: shortDate(d.estimate.earliest, locale), latest: shortDate(d.estimate.latest, locale) })}</span>
                )}
              </span>
              {selected && priced && <span className="shrink-0 font-bold"><MoneyText value={d.freight} /></span>}
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}

export function PromoSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [code, setCode] = useState("");
  const applyAction = findAction(component, "APPLY_PROMO_CODE");
  const d = data<{ codes?: { code: string; valid: boolean; message?: string }[] }>(component);
  if (!component) return null;
  return (
    <section aria-labelledby="promo-heading" className="space-y-2 vs-card p-4 md:p-6">
      <h2 id="promo-heading" className="text-lg font-bold">{t("promoCode")}</h2>
      <div className="flex gap-2">
        <input
          aria-label={t("promoCode")}
          className="flex-1 vs-field"
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />
        <Button
          variant="secondary"
          disabled={!applyAction || code.trim() === ""}
          onClick={() => applyAction && apply([toAction(applyAction, { code: code.trim() })]).then(() => setCode(""))}
        >{t("apply")}</Button>
      </div>
      {(d.codes ?? []).map((c) => {
        const remove = component.actions?.find((a) => a.type === "REMOVE_PROMO_CODE" && a.fixedParams?.code === c.code);
        return (
          <p key={c.code} className="flex items-center gap-2 text-sm">
            <span className="font-mono">{c.code}</span>
            <span className={c.valid ? "text-success-700" : "text-danger-600"}>{c.message}</span>
            {remove && (
              <Button variant="ghost" onClick={() => apply([toAction(remove)])}>{t("remove")}</Button>
            )}
          </p>
        );
      })}
    </section>
  );
}

export function GiftSection({ component, apply }: { component: PageComponent | undefined; apply: (a: Action[]) => Promise<unknown> }) {
  const t = useTranslations("trade.checkoutView");
  const [gift, setGift] = useState(false);
  const flag = component?.actions?.find((a) => a.fixedParams?.path === "orderAttrs.plat.gift_order");
  const message = component?.actions?.find((a) => a.fixedParams?.path === "orderAttrs.plat.gift_message");
  if (!component || !flag) return null;
  return (
    <section className="space-y-2 vs-card p-4 md:p-6">
      <label className="flex cursor-pointer items-center gap-3 text-[15px]">
        <input
          type="checkbox"
          checked={gift}
          onChange={(e) => {
            setGift(e.target.checked);
            apply([toAction(flag, { value: e.target.checked ? "true" : "" })]);
          }}
        />{t("thisOrderIsAGift")}</label>
      {gift && message && <NoteField label={t("giftMessage")} initial="" onSave={(value) => apply([toAction(message, { value })])} />}
    </section>
  );
}
