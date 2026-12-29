import i18n from "./i18n";
/**
 * 后台时间显示统一按站点业务日时区（外部 review 2026-12-19）：原先各页的 toLocaleString 不带时区，按员工浏览器所在
 * 时区显示，而日期筛选、报表按站点业务日时区（site.ts 的 useBusinessZone / businessDayOf）算，两边对不上。
 *
 * 这里不依赖会话与 React（session.ts 要引用它）：员工会话取到后由 session.ts 把站点业务日时区记到模块级的“当前值”，
 * 各模块的 time 小函数、表格列的 render 等拿不到 hook 的地方直接用 formatSiteTime(value)；组件里也可以用 site.ts 的 useSiteTime()。
 * 页面都在 AdminLayout 之下，会话没取到前不渲染页面，所以页面渲染时“当前值”已就绪。
 */

/** 美国站业务日时区（后端 SiteContext.DEFAULT_BUSINESS_ZONE）：会话取不到时的缺省。 */
export const DEFAULT_BUSINESS_ZONE = "America/Los_Angeles";

/** 会话 → 站点业务日时区：取 siteBusinessZone；旧后端没有这个字段时按站点国家推（中国站 Asia/Shanghai），都取不到按美国站。 */
export function businessZoneOf(session?: { siteBusinessZone?: string | null; siteCountry?: string | null } | null): string {
  return session?.siteBusinessZone ?? (session?.siteCountry === "CN" ? "Asia/Shanghai" : DEFAULT_BUSINESS_ZONE);
}

let currentZone = DEFAULT_BUSINESS_ZONE;

/** 当前站点业务日时区（模块级；会话取到前是美国站缺省）。 */
export const currentBusinessZone = () => currentZone;

/** 记下当前站点业务日时区（session.ts 取到会话后调用；测试用它显式设定时区，不传即恢复缺省）。 */
export function setCurrentBusinessZone(zone: string = DEFAULT_BUSINESS_ZONE) {
  currentZone = zone;
}

/** 显示哪一部分：日期时间（缺省）、仅日期、仅时间。 */
export type SiteTimeKind = "datetime" | "date" | "time";

/**
 * 按站点业务日时区显示一个时刻，数字格式同原先的 i18n.language（2026/12/19 08:05:00、2026/12/19、08:05:00）。
 * zone 缺省取当前站点业务日时区。空值由调用方自己决定占位符；不是合法时间的原样返回（不抛错）。
 */
export function formatSiteTime(value: string | number | Date, zone: string = currentZone, kind: SiteTimeKind = "datetime"): string {
  const at = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(at.getTime())) return String(value);
  const options = { timeZone: zone };
  if (kind === "date") return at.toLocaleDateString(i18n.language, options);
  if (kind === "time") return at.toLocaleTimeString(i18n.language, options);
  return at.toLocaleString(i18n.language, options);
}
