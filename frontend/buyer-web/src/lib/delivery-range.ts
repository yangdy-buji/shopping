import { DEFAULT_LOCALE } from "@/i18n/config";

/** 承运商给的预计送达日期（中国站 cn-#126）：“12月29日”，首尾不同时“12月29日 – 12月30日”；不带星期。 */
export function dayRange(from: string, to: string, locale: string = DEFAULT_LOCALE): string {
  const fmt = (d: string) => new Date(`${d}T00:00:00Z`).toLocaleDateString(locale, { month: "short", day: "numeric", timeZone: "UTC" });
  return from === to ? fmt(from) : `${fmt(from)} – ${fmt(to)}`;
}

/** 日期来自顺丰时才显示承运商名称；按平台时效表估算的（没有 carrierCode）不能带顺丰品牌。 */
export function isSfEstimate(carrierCode: string | null | undefined): boolean {
  return carrierCode === "SF";
}

/** 送达窗口文案：同一天显示一个日期，否则 “Nov 6 – Nov 8”。日期为收货地业务日（yyyy-MM-dd），按 UTC 解析避免时区偏移。 */
export function range(from: string, to: string, locale: string = DEFAULT_LOCALE): string {
  const fmt = (d: string) =>
    new Date(`${d}T00:00:00Z`).toLocaleDateString(locale, { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" });
  return from === to ? fmt(from) : `${fmt(from)} – ${fmt(to)}`;
}
