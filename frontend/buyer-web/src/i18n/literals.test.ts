import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * 文案守护的补充（eslint-plugin-i18next 不检查大写常量、默认参数、原生元素事件属性里的字符串）：
 * 去掉注释与 t…("key") 后，源码里不应再有“大写开头、带空格的英文短语”字面量；确需保留的列在 ALLOWED 并写明原因。
 */
const ALLOWED: Record<string, string> = {
  "Customer asked for help": "售后升级原因，给客服看的固定英文",
  "PayPal SDK unavailable": "技术错误，展示时换成 common.genericError",
  "PayPal SDK failed to load": "技术错误，展示时换成 common.genericError",
  "PayPal order not created": "技术错误，展示时换成 common.genericError",
  "VoyageSeek LLC": "法律主体名（运行时设置的缺省值）",
  "District of Columbia": "美国州名（邮寄地址用英文州名）",
  "New Hampshire": "美国州名",
  "New Jersey": "美国州名",
  "New Mexico": "美国州名",
  "New York": "美国州名",
  "North Carolina": "美国州名",
  "North Dakota": "美国州名",
  "Rhode Island": "美国州名",
  "South Carolina": "美国州名",
  "South Dakota": "美国州名",
  "West Virginia": "美国州名",
  "American Express": "卡组织名",
  "Diners Club": "卡组织名",
  "Apple Pay": "钱包品牌名",
  "Google Pay": "钱包品牌名",
  "Search results": "GA4 列表名（分析口径固定英文）",
  "November or December": "政策模板事实值（CMS 正文的一部分，按语言出版本）",
  "December 20, 2026": "政策静态回退的更新日期（与 CMS 种子版本生效日一致，属正文内容）",
  "January 31 of the following year": "政策模板事实值（CMS 正文的一部分，按语言出版本）",
};

const SRC = join(__dirname, "..");

function stripComments(src: string): string {
  let out = "";
  let quote: string | null = null;
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    if (quote) {
      out += c;
      if (c === "\\") out += src[++i] ?? "";
      else if (c === quote) quote = null;
      continue;
    }
    if (c === '"' || c === "'" || c === "`") quote = c;
    if (c === "/" && src[i + 1] === "/" && src[i - 1] !== ":") {
      while (i < src.length && src[i] !== "\n") i++;
      out += "\n";
      continue;
    }
    if (c === "/" && src[i + 1] === "*") {
      const end = src.indexOf("*/", i + 2);
      i = end < 0 ? src.length : end + 1;
      continue;
    }
    out += c;
  }
  return out;
}

describe("买家端文案守护（补充扫描）", () => {
  it("没有漏网的英文短语字面量", () => {
    const bad: string[] = [];
    (function walk(dir: string) {
      for (const e of readdirSync(dir, { withFileTypes: true })) {
        const p = join(dir, e.name);
        if (e.isDirectory()) {
          if (e.name !== "test") walk(p);
          continue;
        }
        if (!/\.tsx?$/.test(e.name) || /\.test\.|\.fixture\.|proxy\.ts|global\.d\.ts|policy-seed\.ts/.test(e.name)) continue;
        // 根布局错误兜底页拿不到文案 Provider，中英文案写在文件里（i18n-guard.mjs 例外清单）
        if (/app\/global-error\.tsx$/.test(p)) continue;
        // 政策正文的静态回退属 CMS 内容（i18n-guard.mjs 例外清单）
        if (/components\/legal\/static\//.test(p)) continue;
        const src = stripComments(readFileSync(p, "utf8"));
        for (const m of src.matchAll(/(["'`])([A-Z][a-z]+ [^"'`\n]*)\1/g)) {
          if (!ALLOWED[m[2]]) bad.push(`${relative(SRC, p)}: ${m[2]}`);
        }
      }
    })(SRC);
    expect(bad).toEqual([]);
  });
});
