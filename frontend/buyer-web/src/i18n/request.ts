import { cookies, headers } from "next/headers";
import { getRequestConfig } from "next-intl/server";
import { DEFAULT_LOCALE, LOCALE_COOKIE, MULTI_LOCALE, SUPPORTED_LOCALES, type Locale } from "./config";
import { getSiteSettings } from "@/lib/site";
import { loadMessages, withBrand } from "./messages";
import { negotiateLocale } from "./negotiate";

/**
 * next-intl 请求配置（不加 URL 前缀，i18n-plan §6.1）：Cookie SHOP_LOCALE → Accept-Language → 默认 en-US。
 * 只有一种语言时直接用默认语言，不读 Cookie / 请求头，保持首页、类目、详情页的 ISR。
 */
export async function resolveRequestLocale(): Promise<Locale> {
  if (!MULTI_LOCALE) return DEFAULT_LOCALE;
  const [h, c] = await Promise.all([headers(), cookies()]);
  return negotiateLocale(SUPPORTED_LOCALES, h.get("accept-language"), c.get(LOCALE_COOKIE)?.value);
}

export default getRequestConfig(async () => {
  const locale = await resolveRequestLocale();
  // 品牌名按站点身份配置（站点设置 brandName）；设置接口取不到时用构建期站点的缺省品牌
  const [messages, settings] = await Promise.all([loadMessages(locale), getSiteSettings()]);
  return { locale, messages: withBrand(messages, settings.site.brandName) };
});
