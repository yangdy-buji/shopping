import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { describe, expect, it } from "vitest";
import enUS from "../locales/en-US.json";
import zhCN from "../locales/zh-CN.json";
import { initialLocale } from ".";

/**
 * 文案守护的补充（eslint-plugin-i18next 看不到大写常量、原生元素的事件属性等位置）：
 * 源码里去掉注释和 t("…") 之后不应再有中文；每个 t("…") 的原文都登记在 zh-CN.json，zh-CN.json 里也没有没人用的 key。
 */
const SRC = join(__dirname, "..");

function sources(): [string, string][] {
  const out: [string, string][] = [];
  (function walk(dir: string) {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.tsx?$/.test(e.name) && !/\.test\.|test-setup|test-utils/.test(e.name)) out.push([relative(SRC, p), readFileSync(p, "utf8")]);
    }
  })(SRC);
  return out;
}

/** 去掉 // 与块注释（不动字符串和模板里的内容）。 */
export function stripComments(src: string): string {
  let out = "";
  let i = 0;
  let quote: string | null = null;
  while (i < src.length) {
    const c = src[i];
    if (quote) {
      out += c;
      if (c === "\\") {
        out += src[i + 1] ?? "";
        i += 2;
        continue;
      }
      if (c === quote) quote = null;
      i++;
      continue;
    }
    if (c === '"' || c === "'" || c === "`") quote = c;
    if (c === "/" && src[i + 1] === "/") {
      while (i < src.length && src[i] !== "\n") i++;
      continue;
    }
    if (c === "/" && src[i + 1] === "*") {
      const end = src.indexOf("*/", i + 2);
      i = end < 0 ? src.length : end + 2;
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

const CALL = /(?<![\w.])(?:t|tr)\("((?:[^"\\]|\\.)*)"/g;

describe("商家后台文案资源", () => {
  const files = sources();

  it("去掉注释与 t(…) 后源码里没有中文", () => {
    const bad: string[] = [];
    for (const [file, src] of files) {
      if (file.startsWith("locales")) continue;
      const rest = stripComments(src).replace(CALL, "");
      for (const line of rest.split("\n")) if (/[㐀-鿿]/.test(line)) bad.push(`${file}: ${line.trim().slice(0, 80)}`);
    }
    expect(bad).toEqual([]);
  });

  it("t(…) 的原文都在 zh-CN.json，zh-CN.json 没有没人用的 key", () => {
    const used = new Set<string>();
    for (const [, src] of files) for (const m of stripComments(src).matchAll(CALL)) used.add(JSON.parse(`"${m[1]}"`));
    const registered = new Set(Object.keys(zhCN));
    expect([...used].filter((k) => !registered.has(k))).toEqual([]);
    expect([...registered].filter((k) => !used.has(k))).toEqual([]);
    for (const [k, v] of Object.entries(zhCN)) expect(v, k).toBeTruthy();
  });

  it("英文与中文的 key 一一对应，插值占位一致，英文里不留中文", () => {
    const vars = (v: string) => [...v.matchAll(/\{\{\s*(\w+)\s*\}\}/g)].map((m) => m[1]).sort().join();
    expect(Object.keys(enUS).sort()).toEqual(Object.keys(zhCN).sort());
    const bad = Object.entries(enUS).filter(([k, v]) => !v || vars(k) !== vars(v) || (k !== "\u4e2d\u6587" && /[㐀-鿿]/.test(v)));
    expect(bad).toEqual([]);
  });

  it("语言先看上次的选择，再看是不是 .cn 域名，再看浏览器，其余用英文", () => {
    expect(initialLocale("zh-CN", "en-US")).toBe("zh-CN");
    expect(initialLocale(null, "zh-TW")).toBe("zh-CN");
    expect(initialLocale("fr", "de-DE")).toBe("en-US");
    expect(initialLocale(null, undefined)).toBe("en-US");
    expect(initialLocale(null, "en-US", "seller.vsshop.cn")).toBe("zh-CN");
    expect(initialLocale("en-US", "zh-CN", "seller.vsshop.cn")).toBe("en-US");
    expect(initialLocale(null, "en-US", "seller.example.com")).toBe("en-US");
  });

  it("去注释不影响字符串里的 // 与 /*", () => {
    expect(stripComments('const a = "http://x"; // 注释\n/* 块 */const b = `/*`;')).toBe('const a = "http://x"; \nconst b = `/*`;');
  });
});
