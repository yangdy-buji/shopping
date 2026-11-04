/**
 * 游客的最近浏览（切片 U1，变更 iteration-5 #207）：只在这台浏览器的 localStorage，只有商品 id 与时间，不含账号或任何联系方式；
 * 登录后合并到账号并清空。买家拒绝分析类同意时不写、已有的清掉（设计“遵守同意设置”）。存储不可用（隐私窗口、禁用）时一律当作没有。
 */
const KEY = "yy_recent_views";
/** 与后端一次合并的上限一致。 */
export const MAX_LOCAL_VIEWS = 50;

export interface LocalView {
  productId: string;
  viewedAt: string;
}

export function readLocalViews(): LocalView[] {
  try {
    const raw = window.localStorage.getItem(KEY);
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (v): v is LocalView =>
        typeof v === "object" &&
        v !== null &&
        /^[1-9][0-9]{0,18}$/.test(String((v as LocalView).productId)) &&
        !Number.isNaN(Date.parse(String((v as LocalView).viewedAt))),
    );
  } catch {
    return [];
  }
}

/** 同一商品只留最新一次，最新的在前。 */
export function rememberLocalView(productId: string, now: Date = new Date()): void {
  try {
    const rest = readLocalViews().filter((v) => v.productId !== productId);
    const next = [{ productId, viewedAt: now.toISOString() }, ...rest].slice(0, MAX_LOCAL_VIEWS);
    window.localStorage.setItem(KEY, JSON.stringify(next));
  } catch {
    // 存储不可用：不记录
  }
}

export function clearLocalViews(): void {
  try {
    window.localStorage.removeItem(KEY);
  } catch {
    // 存储不可用：没有可清的
  }
}
