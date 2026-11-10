/**
 * 日期与数字的展示格式化（i18n-plan §6.1）：一律经 Intl，locale 取当前界面语言（useLocale() / getLocale()）。
 * 各调用点保持原有的选项（时区、是否带时间），只把写死的 "en-US" 换成当前语言；金额见 api-client formatMoney（以后端 Money 为准）。
 */

/** 等同 new Date(iso).toLocaleString(locale, options)；空值为 ""。 */
export function formatDateTime(iso: string | null | undefined, locale: string, options?: Intl.DateTimeFormatOptions): string {
  return iso ? new Date(iso).toLocaleString(locale, options) : "";
}

/** 等同 new Date(iso).toLocaleDateString(locale, options)；空值为 ""。 */
export function formatDate(iso: string | null | undefined, locale: string, options?: Intl.DateTimeFormatOptions): string {
  return iso ? new Date(iso).toLocaleDateString(locale, options) : "";
}

/** 业务日（yyyy-MM-dd，无时区）：按 UTC 正午解析，避免时区让日期前后错一天。 */
export function formatBusinessDate(day: string | null | undefined, locale: string, options?: Intl.DateTimeFormatOptions): string {
  return day ? new Date(`${day}T12:00:00Z`).toLocaleDateString(locale, { ...options, timeZone: "UTC" }) : "";
}

export function formatNumber(value: number, locale: string, options?: Intl.NumberFormatOptions): string {
  return new Intl.NumberFormat(locale, options).format(value);
}
