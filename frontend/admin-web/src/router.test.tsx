import { describe, expect, it } from "vitest";
import { PAGES } from "./router";

describe("router", () => {
  // 按需加载（变更 iteration-5 #1006）：每个页面的 lazy 都能解析出组件，导出名写错会在这里失败
  it("every lazy page resolves to a component", async () => {
    const lazies = PAGES.filter((r) => typeof r.lazy === "function");
    expect(lazies.length).toBeGreaterThan(90);
    for (const r of lazies) {
      const loaded = await (r.lazy as () => Promise<{ Component?: unknown }>)();
      expect(typeof loaded.Component, r.path ?? "index").toBe("function");
    }
  }, 60_000);
});
