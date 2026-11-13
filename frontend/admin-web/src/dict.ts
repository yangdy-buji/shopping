/**
 * 后台内部枚举的字典取值（UAT §6.2 第 9 条，变更 iteration-5 #756、#758）。
 * 各页的字典放在各自的 *Api.ts；这里只放取值方式，保证“未登记的值原样显示、空显示 —”在所有页面一致。
 */

/** 字典取值：未登记的值原样显示（后端新增枚举时不至于空白）；空显示 “—”。 */
export function label(dict: Record<string, string>, v?: string | null): string {
  if (!v) return "—";
  return dict[v] ?? v;
}

/** 显示为“说明（原码）”：渠道码、错误码、审计动作等运营需要拿原码去渠道后台核对或筛选的字段；未登记的原样显示。 */
export function codeText(dict: Record<string, string>, v?: string | null): string {
  if (!v) return "—";
  return dict[v] ? `${dict[v]}（${v}）` : v;
}
