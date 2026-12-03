/**
 * 买家端语言配置（i18n-plan §6.1，设计变更 iteration-5 #560；中国站 cn-#26）。
 * 每个站点构建一种语言：构建时环境变量 SHOP_SITE_LOCALE（next.config.ts 注入，缺省 en-US；中国站镜像构建传 zh-CN），
 * 与后端 shop.i18n.supported-locales 的第一个一致。一站一语言不读请求头 / Cookie，保持 ISR。
 * 加一种语言：新建 messages/{locale}.json（结构同 en-US.json，缺的 key 回退英文），并把 locale 加进 KNOWN_LOCALES。
 */
export const KNOWN_LOCALES = ["en-US", "zh-CN"] as const;

export type Locale = (typeof KNOWN_LOCALES)[number];

/** 构建期站点语言：不认识的值回退 en-US。 */
export function siteLocale(raw: string | undefined): Locale {
  const v = raw?.trim();
  return KNOWN_LOCALES.find((l) => l === v) ?? KNOWN_LOCALES[0];
}

/** 本站支持的语言（列表第一个为默认语言）。 */
export const SUPPORTED_LOCALES: readonly Locale[] = [siteLocale(process.env.SHOP_SITE_LOCALE)];

export const DEFAULT_LOCALE: Locale = SUPPORTED_LOCALES[0];

/** 用户手动选择语言的 Cookie（优先于 Accept-Language）。 */
export const LOCALE_COOKIE = "SHOP_LOCALE";

/** 只有一种语言时不读请求头 / Cookie：读取会让页面变成动态渲染，ISR 与 CDN 缓存失效（买家端前端架构 §2）。 */
export const MULTI_LOCALE = SUPPORTED_LOCALES.length > 1;
