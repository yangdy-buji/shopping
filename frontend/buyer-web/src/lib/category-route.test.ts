import { afterEach, describe, expect, it, vi } from "vitest";
import { decideCategoryRoute, isCategoryPath, resetCategoryCache } from "./category-route";

const tree = [{ id: "1", name: "Kitchen", children: [{ id: "12", name: "Mugs" }] }];

describe("类目页路由判定（UAT E9）", () => {
  afterEach(() => resetCategoryCache());

  it("只处理 /c/{段}", async () => {
    expect(isCategoryPath("/c/kitchen-1")).toBe(true);
    expect(isCategoryPath("/c")).toBe(false);
    expect(isCategoryPath("/c/kitchen-1/x")).toBe(false);
    expect(await decideCategoryRoute("/search", vi.fn())).toEqual({ type: "next" });
  });

  it("类目树 60 秒内复用；缓存里没有且超过 5 秒时重取一次（新上线的类目不误判）", async () => {
    const fetchTree = vi.fn().mockResolvedValue(tree);
    expect(await decideCategoryRoute("/c/kitchen-1", fetchTree, 0)).toEqual({ type: "next" });
    expect(await decideCategoryRoute("/c/mugs-12", fetchTree, 30_000)).toEqual({ type: "next" });
    expect(fetchTree).toHaveBeenCalledTimes(1);
    // 缓存不到 5 秒：不重取，直接 404
    expect(await decideCategoryRoute("/c/x-99", fetchTree, 1_000)).toEqual({ type: "notFound" });
    expect(fetchTree).toHaveBeenCalledTimes(1);
    // 超过 5 秒：重取后找到新类目
    fetchTree.mockResolvedValue([...tree, { id: "99", name: "New" }]);
    expect(await decideCategoryRoute("/c/new-99", fetchTree, 40_000)).toEqual({ type: "next" });
    expect(fetchTree).toHaveBeenCalledTimes(2);
  });

  it("取类目树失败放行", async () => {
    expect(await decideCategoryRoute("/c/kitchen-1", vi.fn().mockRejectedValue(new Error("down")))).toEqual({ type: "next" });
  });
});
