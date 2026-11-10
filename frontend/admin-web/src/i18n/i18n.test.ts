import { describe, expect, it } from "vitest";
import enUS from "../locales/en-US.json";
import zhCN from "../locales/zh-CN.json";
import i18n, { DEFAULT_LOCALE, initialLocale, SUPPORTED_LOCALES, t } from ".";
import { antdLocale } from "./antd";

const placeholders = (s: string) => [...s.matchAll(/\{\{\s*(\w+)\s*\}\}/g)].map((m) => m[1]).sort().join();

describe("管理后台多语言", () => {
  it("缺省 zh-CN；只接受支持列表里的语言", () => {
    expect(DEFAULT_LOCALE).toBe("zh-CN");
    expect(SUPPORTED_LOCALES[0]).toBe("zh-CN");
    expect(initialLocale("zh-CN")).toBe("zh-CN");
    expect(initialLocale("fr")).toBe("zh-CN");
    expect(initialLocale(null)).toBe("zh-CN");
    expect(i18n.language).toBe("zh-CN");
    expect(document.documentElement.lang).toBe("zh-CN");
  });

  it("key 即中文原文；插值不转义 HTML；未登记的 key 原样显示", () => {
    expect(t("加载中")).toBe("加载中");
    expect(t("（追踪号 {{traceId}}）", { traceId: "<a>1" })).toBe("（追踪号 <a>1）");
    expect(t("没有登记的文案")).toBe("没有登记的文案");
  });

  it("其他语言文件：key 都在 zh-CN 里，插值占位一致；切换后缺的 key 回退中文", async () => {
    const base = zhCN as Record<string, string>;
    const problems = Object.entries(enUS as Record<string, string>).filter(
      ([k, v]) => base[k] === undefined || placeholders(k) !== placeholders(v),
    );
    expect(problems).toEqual([]);
    await i18n.changeLanguage("en-US");
    try {
      expect(t("加载中")).toBe("Loading");
      expect(t("没有登记的文案")).toBe("没有登记的文案");
    } finally {
      await i18n.changeLanguage("zh-CN");
    }
  });

  it("Ant Design 语言包随界面语言，未知语言用中文", () => {
    expect(antdLocale("en-US").locale).toBe("en");
    expect(antdLocale("zh-CN").locale).toBe("zh-cn");
    expect(antdLocale("xx").locale).toBe("zh-cn");
  });
});
