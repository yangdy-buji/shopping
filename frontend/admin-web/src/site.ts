import { useStaffSession } from "./session";
import { businessZoneOf, DEFAULT_BUSINESS_ZONE, formatSiteTime, type SiteTimeKind } from "./siteTime";

export { DEFAULT_BUSINESS_ZONE, formatSiteTime, type SiteTimeKind } from "./siteTime";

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

/**
 * 站点业务日时区（shop.site.business-zone，cn-#2；变更 iteration-5 #919）：取员工会话的 siteBusinessZone；旧后端没有这个字段时
 * 按站点国家推（中国站 Asia/Shanghai），都取不到按美国站。报表“今天”、业务日口径的日期都按它算，不要再写死洛杉矶。
 */
export function useBusinessZone(): string {
  return businessZoneOf(useStaffSession().data);
}

/**
 * 按站点业务日时区显示时间的 hook 版（外部 review 2026-12-19）：返回绑定了当前站点时区的格式化函数，会话变化时跟着重渲染。
 * 模块级的 time 小函数、表格列 render 等拿不到 hook 的地方直接用 formatSiteTime(value)。
 */
export function useSiteTime(): (value: string | number | Date, kind?: SiteTimeKind) => string {
  const zone = useBusinessZone();
  return (value, kind) => formatSiteTime(value, zone, kind);
}

/** 某一时刻在站点业务日时区里的日期，yyyy-MM-dd。 */
export function businessDayOf(at: Date | number, zone: string = DEFAULT_BUSINESS_ZONE): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date(at));
}

/**
 * 业务日 yyyy-MM-dd 在站点时区里 0 点对应的时刻（按日期筛选时转成接口要的 UTC 时刻；后台验收 2026-12-18 D3）。
 * 夏令时切换日按当天 0 点的实际偏移算。
 */
export function businessDayStart(day: string, zone: string = DEFAULT_BUSINESS_ZONE): Date {
  const [y, m, d] = day.split("-").map(Number);
  const wall = Date.UTC(y, m - 1, d);
  let at = wall;
  for (let i = 0; i < 2; i++) at = wall - zoneOffsetMs(new Date(at), zone);
  return new Date(at);
}

/** 某一时刻该时区相对 UTC 的偏移（毫秒，东正西负）。 */
function zoneOffsetMs(at: Date, zone: string): number {
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone: zone,
    hourCycle: "h23",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  }).formatToParts(at);
  const v = (type: string) => Number(parts.find((p) => p.type === type)?.value);
  return Date.UTC(v("year"), v("month") - 1, v("day"), v("hour"), v("minute"), v("second")) - Math.floor(at.getTime() / 1000) * 1000;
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
