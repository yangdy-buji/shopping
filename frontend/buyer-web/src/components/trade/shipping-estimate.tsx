"use client";

import { useEffect, useId, useState, useSyncExternalStore } from "react";
import { useLocale, useTranslations } from "next-intl";
import { accountApi } from "@/lib/account";
import { geoApi, type GeoRegion } from "@/lib/address";
import { dayRange, isSfEstimate, range } from "@/lib/delivery-range";
import { useSession } from "@/lib/session";
import { isMunicipality, provinceOf, readShipRegion, rememberShipRegion, subscribeShipRegion } from "@/lib/ship-region";
import type { StoreFreeShipping } from "@/lib/site";
import { tradeApi, type MoneyData, type ShippingEstimate, type ShippingEstimateItem } from "@/lib/trade";
import { BrandIcon, type BrandMethod } from "./brand-icons";
import { MoneyText } from "./parts";

/** 配送省市：本浏览器记住的优先；没有时已登录买家取默认收货地址所在市。 */
function useShipRegion(): string {
  const region = useSyncExternalStore(subscribeShipRegion, readShipRegion, () => "");
  const session = useSession();
  const lookUp = region === "" && session.status === "authenticated";
  useEffect(() => {
    if (!lookUp) return;
    accountApi.addresses().then(
      (list) => rememberShipRegion((list.find((a) => a.isDefault) ?? list[0])?.address?.regionCode),
      () => undefined,
    );
  }, [lookUp]);
  return region;
}

type Result = { key: string; estimate: ShippingEstimate | null };

/** 按省或市试算；换地区、换数量后丢弃过期的响应。estimate 为 undefined 表示还在查询，null 表示查询失败。 */
function useEstimate(region: string, items: ShippingEstimateItem[]): ShippingEstimate | null | undefined {
  const key = region && items.length > 0 ? `${region}|${items.map((i) => `${i.offerId}:${i.quantity}`).join(",")}` : "";
  const [result, setResult] = useState<Result | null>(null);
  useEffect(() => {
    if (!key) return;
    let alive = true;
    tradeApi.shippingEstimate(region, items).then(
      (estimate) => alive && setResult({ key, estimate }),
      () => alive && setResult({ key, estimate: null }),
    );
    return () => {
      alive = false;
    };
    // items 每次渲染都是新数组，内容已在 key 里
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  return result?.key === key ? result.estimate : undefined;
}

const isArray = (list: unknown): list is GeoRegion[] => Array.isArray(list);

/** 所选省下的市；直辖市没有市一级，返回空。换省后丢弃过期的响应。 */
function useCities(province: string): GeoRegion[] {
  const [result, setResult] = useState<{ province: string; cities: GeoRegion[] } | null>(null);
  useEffect(() => {
    if (!province || isMunicipality(province)) return;
    let alive = true;
    geoApi.regions(province).then(
      (list) => alive && setResult({ province, cities: isArray(list) ? list : [] }),
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, [province]);
  return result?.province === province ? result.cities : [];
}

/** 小计是否达到全店包邮门槛（只是预估，是否包邮以结算计价为准）。 */
export function reachesFreeShipping(fs: StoreFreeShipping | null | undefined, subtotal: MoneyData | undefined): boolean {
  if (!fs || !subtotal || subtotal.currency !== fs.threshold.currency) return false;
  return Number(subtotal.amount) > 0 && Number(subtotal.amount) >= Number(fs.threshold.amount);
}

/**
 * 中国站运费与预计送达（变更 cn-#99）：选省份后显示运费（达到包邮门槛显示“包邮”）与预计送达日期，与结算页同一口径。
 * 市可以不选；选到市时，日期可能来自当前物流商（顺丰），此时显示“顺丰速运”（cn-#126）。
 * 商品页传一件商品，购物车传已勾选的商品。
 */
export function ShippingEstimateBox({
  items,
  subtotal,
  freeShipping,
}: {
  items: ShippingEstimateItem[];
  subtotal?: MoneyData;
  freeShipping?: StoreFreeShipping | null;
}) {
  const t = useTranslations("trade.shippingEstimate");
  const locale = useLocale();
  const id = useId();
  const region = useShipRegion();
  const [provinces, setProvinces] = useState<GeoRegion[]>([]);
  const province = provinceOf(region);
  const cities = useCities(province);
  const estimate = useEstimate(region, items);
  useEffect(() => {
    let alive = true;
    geoApi.regions().then(
      (list) => alive && setProvinces(isArray(list) ? list : []),
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, []);
  if (items.length === 0 || estimate?.shippable === false) return null;
  const known = provinces.some((p) => p.code === province);
  return (
    <div className="space-y-2 text-sm" data-testid="shipping-estimate">
      <div className="flex items-center justify-between gap-3">
        <label htmlFor={id}>{t("deliverTo")}</label>
        <select id={id} className="vs-field max-w-44" value={known ? province : ""} onChange={(e) => rememberShipRegion(e.target.value)}>
          <option value="" disabled>{t("chooseProvince")}</option>
          {provinces.map((p) => (
            <option key={p.code} value={p.code}>{p.name}</option>
          ))}
        </select>
      </div>
      {known && cities.length > 0 && (
        <div className="flex items-center justify-between gap-3">
          <label htmlFor={`${id}-city`}>{t("city")}</label>
          <select id={`${id}-city`} className="vs-field max-w-44" value={cities.some((c) => c.code === region) ? region : ""} onChange={(e) => rememberShipRegion(e.target.value || province)}>
            <option value="">{t("anyCity")}</option>
            {cities.map((c) => (
              <option key={c.code} value={c.code}>{c.name}</option>
            ))}
          </select>
        </div>
      )}
      {!region ? (
        <p className="text-ink-muted">{t("chooseToSee")}</p>
      ) : estimate === undefined ? (
        <p role="status" className="text-ink-muted">{t("checking")}</p>
      ) : estimate === null ? (
        <p role="status" className="text-ink-muted">{t("unavailable")}</p>
      ) : !estimate.deliverable ? (
        <p role="status" className="text-danger-600">{estimate.reason ?? t("undeliverable")}</p>
      ) : (
        <dl role="status" className="space-y-2">
          <div className="flex justify-between gap-3">
            <dt>{t("shipping")}</dt>
            <dd className="font-semibold" data-testid="estimated-freight">
              {Number(estimate.freight?.amount) === 0 || reachesFreeShipping(freeShipping, subtotal) ? t("free") : <MoneyText value={estimate.freight as { amount?: string; currency?: string } | undefined} />}
            </dd>
          </div>
          {estimate.earliest && estimate.latest && (
            <div className="flex justify-between gap-3">
              <dt>{t(isSfEstimate(estimate.carrierCode) ? "sfExpress" : "arrival")}</dt>
              <dd className="text-right font-semibold" data-testid="estimated-arrival">
                {isSfEstimate(estimate.carrierCode)
                  ? t("carrierArrival", { date: dayRange(estimate.earliest, estimate.latest, locale) })
                  : range(estimate.earliest, estimate.latest, locale)}
              </dd>
            </div>
          )}
        </dl>
      )}
    </div>
  );
}

/** 与收银台同一顺序：支付宝在前（cn-#132）。 */
const BRAND_ORDER: BrandMethod[] = ["ALIPAY", "WECHAT_PAY"];

/** 购物车里列出本浏览器能用的支付方式（与收银台同一判定）；取不到时不显示。 */
export function AcceptedPayments() {
  const t = useTranslations("trade.shippingEstimate");
  const [methods, setMethods] = useState<BrandMethod[]>([]);
  useEffect(() => {
    let alive = true;
    tradeApi.sitePaymentMethods().then(
      (list) => alive && setMethods(BRAND_ORDER.filter((m) => Array.isArray(list) && list.includes(m))),
      () => undefined,
    );
    return () => {
      alive = false;
    };
  }, []);
  if (methods.length === 0) return null;
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm" data-testid="accepted-payments">
      <span className="text-ink-muted">{t("payWith")}</span>
      {methods.map((m) => (
        <span key={m} className="inline-flex items-center gap-1.5">
          <BrandIcon method={m} size={18} />
          {t(m === "WECHAT_PAY" ? "wechatPay" : "alipay")}
        </span>
      ))}
    </div>
  );
}
