import { createTranslator } from "next-intl";
import { describe, expect, it } from "vitest";
import enUS from "../../messages/en-US.json";
import zhCN from "../../messages/zh-CN.json";

/**
 * 中国站文案资源守护（C4-2e，设计 23 页 §5.10）：zh-CN 覆盖 en-US 的每个键；每条中文都能按 ICU 解析与渲染，
 * 参数名、富文本标签与英文一致。母语审校不在这里（清单见 docs/handoff.md）。
 */
type Tree = { [k: string]: string | Tree };

function flat(tree: Tree, prefix = ""): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(tree)) {
    if (typeof v === "string") out[prefix + k] = v;
    else Object.assign(out, flat(v, `${prefix}${k}.`));
  }
  return out;
}

const en = flat(enUS as Tree);
const zh = flat(zhCN as Tree);

const ARG = /\{\s*([A-Za-z_]\w*)\s*(?:,\s*(\w+))?/g;
const TAG = /<\/?([A-Za-z][\w-]*)\s*\/?>/g;

function args(msg: string): Map<string, string | undefined> {
  const m = new Map<string, string | undefined>();
  for (const [, name, type] of msg.matchAll(ARG)) if (!m.has(name) || type) m.set(name, type);
  return m;
}
const tags = (msg: string) => [...msg.matchAll(TAG)].map((t) => t[1]).sort();

/** 给每个参数一个能渲染的值：数字类给 2，日期给固定时间，select 给 other，其余给字符串。 */
function values(msg: string): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [name, type] of args(msg)) {
    out[name] = type === "plural" || type === "number" || type === "selectordinal" ? 2 : type === "date" || type === "time" ? new Date(Date.UTC(2026, 11, 3)) : type === "select" ? "other" : "x";
  }
  for (const tag of new Set(tags(msg))) out[tag] = (chunks: string) => `[${chunks}]`;
  return out;
}

describe("中国站 zh-CN 文案", () => {
  it("覆盖 en-US 的每个键，没有多出的键", () => {
    expect(Object.keys(en).filter((k) => !(k in zh))).toEqual([]);
    expect(Object.keys(zh).filter((k) => !(k in en))).toEqual([]);
  });

  it("参数名与富文本标签和英文一致", () => {
    const bad: string[] = [];
    for (const [k, z] of Object.entries(zh)) {
      const e = en[k];
      if (e === undefined) continue;
      if ([...args(e).keys()].sort().join() !== [...args(z).keys()].sort().join()) bad.push(`${k}: 参数`);
      if (tags(e).join() !== tags(z).join()) bad.push(`${k}: 标签`);
    }
    expect(bad).toEqual([]);
  });

  it("每条中文都能按 ICU 渲染", () => {
    const errors: string[] = [];
    const t = createTranslator({
      locale: "zh-CN",
      messages: zhCN as Tree,
      timeZone: "Asia/Shanghai",
      onError: (e) => errors.push(e.message),
      getMessageFallback: ({ key }) => `!!${key}`,
    });
    for (const [k, z] of Object.entries(zh)) {
      const out = t.markup(k as never, values(z) as never);
      if (out.startsWith("!!")) errors.push(`${k}: 渲染失败`);
    }
    expect(errors).toEqual([]);
  });
});
