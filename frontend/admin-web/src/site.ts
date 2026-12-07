import { useStaffSession } from "./session";

/**
 * 站点国家（中国站 C4-2d2，变更 cn-#47）：取员工会话的 siteCountry，取不到时按美国站（现有行为）。后台页按站点切换公斤 / 盎司、
 * 省份 / 州、人民币 / 美元的录入方式；库里重量仍是盎司（与后端 common-core Units 同一换算）。
 */
export function useSiteCountry(): string {
  return useStaffSession().data?.siteCountry ?? "US";
}

export function useChinaSite(): boolean {
  return useSiteCountry() === "CN";
}

/** 站点币种：中国站人民币，美国站美元（写运费等金额的 currency）。 */
export const siteCurrency = (china: boolean) => (china ? "CNY" : "USD");
export const currencySymbol = (china: boolean) => (china ? "¥" : "$");

/** 币种前缀：美元 "$"、人民币 "¥"，其他币种用代码加空格（如 "EUR "）。 */
export const currencyPrefix = (currency: string) => (currency === "USD" ? "$" : currency === "CNY" ? "¥" : `${currency} `);

/**
 * 金额展示（各页面共用，全局 review H10）：按金额对象自带的币种加前缀，金额原样显示（不重新格式化）；空值显示 empty。
 * 金额对象没带币种时用 fallbackCurrency（调用方传站点币种 siteCurrency(china)）；两者都没有只显示数字，不猜币种。
 */
export function moneyText(
  m?: { amount?: string | null; currency?: string | null } | null,
  empty = "—",
  fallbackCurrency?: string,
): string {
  if (!m?.amount) return empty;
  const currency = m.currency ?? fallbackCurrency;
  return currency ? `${currencyPrefix(currency)}${m.amount}` : m.amount;
}

/** 1 盎司的克数（common-core Units.GRAMS_PER_OUNCE）。 */
export const GRAMS_PER_OUNCE = 28.349523125;

const trim = (n: number, digits: number) => String(Number(n.toFixed(digits)));

/** 公斤 → 盎司：先换成克，再按 Units.gramsToOunces 保留 2 位小数（库里 DECIMAL(10,2) 盎司）。空串原样返回。 */
export function kgToOz(kg: string | undefined): string | undefined {
  if (kg === undefined || kg === null || String(kg).trim() === "") return kg;
  const n = Number(kg);
  if (!Number.isFinite(n)) return kg;
  return trim((n * 1000) / GRAMS_PER_OUNCE, 2);
}

/** 盎司 → 公斤：保留 3 位小数（到克），末尾 0 去掉。 */
export function ozToKg(oz: string | undefined): string | undefined {
  if (oz === undefined || oz === null || String(oz).trim() === "") return oz;
  const n = Number(oz);
  if (!Number.isFinite(n)) return oz;
  return trim((n * GRAMS_PER_OUNCE) / 1000, 3);
}
