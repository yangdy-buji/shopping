import { DEFAULT_LOCALE } from "@/i18n/config";

/** 送达窗口文案：同一天显示一个日期，否则 “Nov 6 – Nov 8”。日期为收货地业务日（yyyy-MM-dd），按 UTC 解析避免时区偏移。 */
export function range(from: string, to: string, locale: string = DEFAULT_LOCALE): string {
  const fmt = (d: string) =>
    new Date(`${d}T00:00:00Z`).toLocaleDateString(locale, { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" });
  return from === to ? fmt(from) : `${fmt(from)} – ${fmt(to)}`;
}
