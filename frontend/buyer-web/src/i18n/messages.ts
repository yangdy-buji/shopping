import enUS from "../../messages/en-US.json";
import { DEFAULT_LOCALE } from "./config";

export type Messages = typeof enUS;

type Tree = { [key: string]: string | Tree };

/** 以英文为底合并：其他语言缺的 key 回退英文（与后端资源文件的回退一致）。 */
export function mergeMessages(base: Tree, override: Tree): Tree {
  const out: Tree = { ...base };
  for (const [k, v] of Object.entries(override)) {
    const b = base[k];
    out[k] = typeof v === "object" && typeof b === "object" ? mergeMessages(b, v) : v;
  }
  return out;
}

export async function loadMessages(locale: string): Promise<Messages> {
  if (locale === DEFAULT_LOCALE) return enUS;
  const other = (await import(`../../messages/${locale}.json`)).default as Tree;
  return mergeMessages(enUS as Tree, other) as Messages;
}

/** 只取指定命名空间（点分路径）的文案，按原结构返回。 */
export function pickMessages(messages: Messages, namespaces: readonly string[]): Partial<Messages> {
  const out: Tree = {};
  for (const ns of namespaces) {
    const path = ns.split(".");
    let src: Tree | string | undefined = messages as unknown as Tree;
    for (const p of path) src = typeof src === "object" ? src[p] : undefined;
    if (src === undefined) continue;
    let node = out;
    for (const p of path.slice(0, -1)) node = (node[p] ??= {}) as Tree;
    node[path[path.length - 1]] = src;
  }
  return out as unknown as Partial<Messages>;
}
