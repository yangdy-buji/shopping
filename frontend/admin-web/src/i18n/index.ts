import i18n from "i18next";
import { initReactI18next } from "react-i18next";
import enUS from "../locales/en-US.json";
import zhCN from "../locales/zh-CN.json";

/**
 * 管理后台多语言（i18n-plan §6.2，设计变更 iteration-5 #575）：react-i18next，缺省 zh-CN（运营后台现有文案均为中文）。
 * key 即中文原文（keySeparator / nsSeparator 关闭），资源文件 src/locales/{locale}.json；缺的 key 回退 zh-CN。
 * 加一种语言：补齐 src/locales/{locale}.json，把 locale 加进 SUPPORTED_LOCALES，并在 ANTD_LOCALES（main.tsx）登记 Ant Design 语言包。
 * 切换语言写 localStorage 后整页刷新（模块级常量里的文案在加载时取值）。
 */
export const SUPPORTED_LOCALES = ["zh-CN"] as const;
export type AdminLocale = (typeof SUPPORTED_LOCALES)[number] | "en-US";
export const DEFAULT_LOCALE: AdminLocale = "zh-CN";
export const LOCALE_STORAGE_KEY = "admin.locale";

export function initialLocale(stored: string | null | undefined): AdminLocale {
  return (SUPPORTED_LOCALES as readonly string[]).includes(stored ?? "") ? (stored as AdminLocale) : DEFAULT_LOCALE;
}

function readStored(): string | null {
  try {
    return localStorage.getItem(LOCALE_STORAGE_KEY);
  } catch {
    return null;
  }
}

void i18n.use(initReactI18next).init({
  resources: { "zh-CN": { translation: zhCN }, "en-US": { translation: enUS } },
  lng: initialLocale(readStored()),
  fallbackLng: DEFAULT_LOCALE,
  keySeparator: false,
  nsSeparator: false,
  interpolation: { escapeValue: false },
  initAsync: false,
});

if (typeof document !== "undefined") document.documentElement.lang = i18n.language;

/** 取文案（模块级常量与组件里都可用）。 */
export const t = i18n.t.bind(i18n) as (key: string, values?: Record<string, unknown>) => string;

export default i18n;
