/**
 * 买家端语言配置（i18n-plan §6.1，设计变更 iteration-5 #560）。加一种语言：
 *   1. 新建 messages/{locale}.json（结构同 en-US.json，缺的 key 回退英文）；
 *   2. 把 locale 加进下面的 SUPPORTED_LOCALES；后端同时加 messages_{locale}.properties 与 shop.i18n.supported-locales。
 * 列表第一个为默认语言（与后端 shop.i18n.supported-locales 的约定一致）。
 */
export const SUPPORTED_LOCALES = ["en-US"] as const;

export type Locale = (typeof SUPPORTED_LOCALES)[number];

export const DEFAULT_LOCALE: Locale = SUPPORTED_LOCALES[0];

/** 用户手动选择语言的 Cookie（优先于 Accept-Language）。 */
export const LOCALE_COOKIE = "SHOP_LOCALE";

/** 只有一种语言时不读请求头 / Cookie：读取会让页面变成动态渲染，ISR 与 CDN 缓存失效（买家端前端架构 §2）。 */
export const MULTI_LOCALE = SUPPORTED_LOCALES.length > 1;
