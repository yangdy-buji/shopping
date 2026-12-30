import type { CategoryItem } from "../../api";

/** 类目树展平为 id → 名称。 */
export function categoryNames(tree: CategoryItem[] = [], out = new Map<string, string>()) {
  for (const c of tree) {
    if (c.categoryId && c.name) out.set(c.categoryId, c.name);
    categoryNames(c.children, out);
  }
  return out;
}
