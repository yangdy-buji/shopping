import { describe, expect, it } from "vitest";
import { MENU, filterMenu, menuLocation, type MenuNode } from "./menu";
import { COMPACT_GROUPS, canCompact, compactMenu } from "./menuCompact";

const leaves = (nodes: MenuNode[]): MenuNode[] => nodes.flatMap((n) => (n.children ? leaves(n.children) : [n]));

describe("精简版菜单", () => {
  it("每一项都来自标准版：名称、路径、权限点相同，且有图标、不重复", () => {
    const standard = new Map(leaves(MENU).map((n) => [n.key, n]));
    const keys = COMPACT_GROUPS.flatMap((g) => g.items.map(([k]) => k));
    expect(new Set(keys).size).toBe(keys.length);
    const compact = leaves(compactMenu());
    expect(compact.map((n) => n.key)).toEqual(keys);
    for (const n of compact) {
      const s = standard.get(n.key)!;
      expect([n.label, n.path, n.permission]).toEqual([s.label, s.path, s.permission]);
      expect(n.icon, n.key).toBeTruthy();
    }
  });

  it("按权限过滤后只留有权的项，空组不显示；详情页高亮所在列表页", () => {
    const menu = compactMenu(filterMenu(MENU, new Set(["trade:order:read"])));
    expect(menu.map((g) => g.key)).toEqual(["compact-home", "compact-order"]);
    expect(leaves(menu).map((n) => n.path)).toEqual(["/", "/orders"]);
    expect(menuLocation("/orders/S1", menu)).toEqual({ selectedKey: "/orders", openKeys: [] });
  });

  it("只有工作台、或与标准版一样多时不提供切换", () => {
    const can = (...p: string[]) => canCompact(filterMenu(MENU, new Set(p)));
    expect(can("*")).toBe(true);
    expect(can("b2b:listing")).toBe(false);
    expect(can("cs:case")).toBe(false);
  });
});
