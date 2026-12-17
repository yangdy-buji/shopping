import enUS from "../../messages/en-US.json";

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
  // 英文是底本；中国站的站点默认语言是 zh-CN，不能按“默认语言”直接返回英文（cn-#50 部署时发现）
  if (locale === "en-US") return enUS;
  const other = (await import(`../../messages/${locale}.json`)).default as Tree;
  return mergeMessages(enUS as Tree, other) as Messages;
}

/** 文案里的站点品牌占位（用户 2026-12-17：品牌按业务身份配置）：加载时换成站点设置的 brandName，next-intl 拿到的已是实际品牌名（不用 {brand}：它是已有的卡品牌参数）。 */
export const BRAND_TOKEN = "{siteBrand}";

function brandTree(tree: Tree, brand: string): Tree {
  const out: Tree = {};
  for (const [k, v] of Object.entries(tree)) {
    out[k] = typeof v === "string" ? (v.includes(BRAND_TOKEN) ? v.split(BRAND_TOKEN).join(brand) : v) : brandTree(v, brand);
  }
  return out;
}

/**
 * 把文案里的 {siteBrand} 换成站点品牌名。品牌名按 ICU 字面量转义（单引号成对、去掉花括号），换完的文案仍是合法的 ICU 消息。
 */
export function withBrand<T>(messages: T, brand: string): T {
  const safe = brand.replace(/[{}]/g, "").replace(/'/g, "''");
  return brandTree(messages as unknown as Tree, safe) as unknown as T;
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
