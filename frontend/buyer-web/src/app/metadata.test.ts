import type { Metadata } from "next";
import { describe, expect, it } from "vitest";

/** 页面标题与描述走资源（SEO，i18n-plan §6.1）：不带参数的 generateMetadata 都能取到文案，不会落成 key。 */
const pages = import.meta.glob<{ generateMetadata?: (...args: unknown[]) => Promise<Metadata> }>("./**/page.tsx");

describe("页面 metadata", () => {
  it("静态页面的标题与描述来自 en-US.json", async () => {
    let checked = 0;
    for (const [path, load] of Object.entries(pages)) {
      const mod = await load();
      if (!mod.generateMetadata || mod.generateMetadata.length > 0) continue;
      const md = await mod.generateMetadata();
      const title = typeof md.title === "string" ? md.title : "";
      expect(title, path).toMatch(/^[A-Z]/);
      expect(title, path).not.toMatch(/^(page|legal)\./);
      if (md.description) expect(String(md.description), path).not.toMatch(/^(page|legal)\./);
      checked++;
    }
    expect(checked).toBeGreaterThan(40);
  });
});
