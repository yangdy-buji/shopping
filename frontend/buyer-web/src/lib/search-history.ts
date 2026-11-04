/** 个人搜索历史只存在浏览器本地，不上传（搜索与导购“热搜与搜索历史”）。存储可能不可用（隐私模式），读写都不抛异常。 */
const KEY = "shop.search-history";
const MAX = 8;

export function readSearchHistory(): string[] {
  try {
    const raw = window.localStorage.getItem(KEY);
    const list: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(list) ? list.filter((s): s is string => typeof s === "string").slice(0, MAX) : [];
  } catch {
    return [];
  }
}

export function addSearchHistory(term: string): void {
  const t = term.trim();
  if (!t) return;
  try {
    const rest = readSearchHistory().filter((s) => s.toLowerCase() !== t.toLowerCase());
    window.localStorage.setItem(KEY, JSON.stringify([t, ...rest].slice(0, MAX)));
  } catch {
    // 存储不可用时不记历史
  }
}

export function clearSearchHistory(): void {
  try {
    window.localStorage.removeItem(KEY);
  } catch {
    // 同上
  }
}
