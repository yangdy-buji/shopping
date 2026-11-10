/**
 * 语言协商，与后端 Spring AcceptHeaderLocaleResolver（common I18nConfiguration，i18n-plan §4.1）同一规则，
 * 两端对同一请求选出同一语言：
 *   1. Cookie SHOP_LOCALE 是支持的语言 → 用它（用户手动选择；后端只认 Accept-Language，前端请求按所选语言发 Accept-Language）；
 *   2. Accept-Language 按 q 值从高到低：语言 + 地区精确匹配即返回；否则记下第一个“同语言且不带地区”的支持项；
 *   3. 都没有 → 支持列表第一个（默认语言）。
 * 比较不区分大小写，返回支持列表里的原样写法。
 */
export function negotiateLocale<T extends string>(
  supported: readonly T[],
  acceptLanguage?: string | null,
  cookieLocale?: string | null,
): T {
  const fallback = supported[0];
  const find = (tag: string) => supported.find((s) => s.toLowerCase() === tag.toLowerCase());
  if (cookieLocale) {
    const hit = find(cookieLocale.trim());
    if (hit) return hit;
  }
  let languageMatch: T | undefined;
  for (const tag of parseAcceptLanguage(acceptLanguage)) {
    const exact = find(tag);
    if (exact) return exact;
    if (!languageMatch) {
      const lang = tag.split("-")[0].toLowerCase();
      languageMatch = supported.find((s) => !s.includes("-") && s.toLowerCase() === lang);
    }
  }
  return languageMatch ?? fallback;
}

/** 解析 Accept-Language，按 q 值降序（同 q 保持原顺序），去掉 q = 0 与通配符。 */
export function parseAcceptLanguage(header?: string | null): string[] {
  if (!header) return [];
  return header
    .split(",")
    .map((part, index) => {
      const [tag, ...params] = part.trim().split(";");
      const q = params.map((p) => p.trim()).find((p) => p.startsWith("q="));
      const weight = q ? Number(q.slice(2)) : 1;
      return { tag: tag.trim(), weight: Number.isFinite(weight) ? weight : 0, index };
    })
    .filter((e) => e.tag && e.tag !== "*" && e.weight > 0)
    .sort((a, b) => b.weight - a.weight || a.index - b.index)
    .map((e) => e.tag);
}
