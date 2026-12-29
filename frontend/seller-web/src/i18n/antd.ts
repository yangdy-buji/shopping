import type { Locale } from "antd/es/locale";
import enUS from "antd/locale/en_US";
import zhCN from "antd/locale/zh_CN";

/** Ant Design 组件内置文案（分页、日期选择、空状态、确认按钮等）的语言包，与界面语言一致；加语言时在这里登记。 */
export const ANTD_LOCALES: Record<string, Locale> = { "zh-CN": zhCN, "en-US": enUS };

export function antdLocale(language: string): Locale {
  return ANTD_LOCALES[language] ?? zhCN;
}
