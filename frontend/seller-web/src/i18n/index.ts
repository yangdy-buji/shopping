import i18n from "i18next";
import { initReactI18next } from "react-i18next";
import enUS from "../locales/en-US.json";
import zhCN from "../locales/zh-CN.json";

/**
 * 商家后台多语言：key 即中文原文，两份资源都要齐（locales.test 校验）。语言先看上次的选择；没选过时 .cn 域名（中国站）用中文，其他域名看浏览器语言，不是中文就用英文。
 * 切换语言写 localStorage 后整页刷新（模块级常量里的文案在加载时取值）。
 */
export type SellerLocale = "zh-CN" | "en-US";
export const LOCALE_STORAGE_KEY = "seller.locale";

export function initialLocale(stored: string | null | undefined, browser: string | undefined, host = ""): SellerLocale {
  if (stored === "zh-CN" || stored === "en-US") return stored;
  if (host.endsWith(".cn")) return "zh-CN";
  return browser?.toLowerCase().startsWith("zh") ? "zh-CN" : "en-US";
}

function readStored(): string | null {
  try {
    return localStorage.getItem(LOCALE_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function switchLocale(locale: SellerLocale): void {
  try {
    localStorage.setItem(LOCALE_STORAGE_KEY, locale);
  } catch {
    // 存储不可用（隐私模式）：刷新后仍按浏览器语言
  }
  window.location.reload();
}

void i18n.use(initReactI18next).init({
  resources: { "zh-CN": { translation: zhCN }, "en-US": { translation: enUS } },
  lng: initialLocale(readStored(), typeof navigator === "undefined" ? undefined : navigator.language, typeof location === "undefined" ? undefined : location.hostname),
  fallbackLng: "zh-CN",
  keySeparator: false,
  nsSeparator: false,
  interpolation: { escapeValue: false },
  initAsync: false,
});

if (typeof document !== "undefined") document.documentElement.lang = i18n.language;

/** 取文案（模块级常量与组件里都可用）。 */
export const t = i18n.t.bind(i18n) as (key: string, values?: Record<string, unknown>) => string;

export default i18n;
