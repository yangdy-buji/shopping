import { readdirSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { createElement, type ReactNode } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { POLICY_SEED_ORDER, STATIC_POLICIES } from "./policy-seed";

/**
 * 政策页迁移脚本生成器（变更 iteration-5 #520）：把静态页渲染成模板写入 Flyway 脚本。平时跳过（迁移不可改），
 * 只有 GENERATE_POLICY_SEED=1 且脚本还没入库时才写：
 *   GENERATE_POLICY_SEED=1 npx vitest run src/components/legal/policy-seed.generate.test.tsx
 * 占位符靠哨兵值：事实值与站点配置替换成 @@…@@，渲染后再换成 {{…}}；ContactEmail / MailingAddress 渲染成同名受限标签。
 */
vi.mock("@/lib/legal", async (orig) => {
  const actual = await orig<typeof import("@/lib/legal")>();
  const facts = Object.fromEntries(Object.keys(actual.POLICY_FACTS).map((k) => [k, `@@F.${k}@@`]));
  return { ...actual, POLICY_FACTS: facts };
});
vi.mock("@/components/legal/legal-page", async (orig) => {
  const actual = await orig<typeof import("@/components/legal/legal-page")>();
  return {
    ...actual,
    ContactEmail: ({ subject }: { subject?: string }) => createElement("contact-email", { subject }),
    MailingAddress: ({ subject }: { subject?: string }) => createElement("mailing-address", { subject }),
  };
});

const SENTINEL_LEGAL = { entityName: "@@legal.entityName@@", contactEmail: "@@legal.contactEmail@@", address: "@@legal.address@@" };
const FILE = "V202612225801__search__policy_pages.sql";
const MIGRATIONS = resolve(__dirname, "../../../../../db/migration");

const sql = (s: string) => `'${s.replace(/\\/g, "\\\\").replace(/'/g, "''")}'`;

function toTemplate(node: ReactNode) {
  const html = renderToStaticMarkup(node).replace(/@@((?:F|legal)\.[A-Za-z]+)@@/g, "{{$1}}");
  const m = /^<article [^>]*><header [^>]*><h1 [^>]*>(.*?)<\/h1><p [^>]*>Last updated: [^<]*<\/p><\/header>(.*)<\/article>$/s.exec(html);
  if (!m) throw new Error("unexpected shell");
  // 标题走版本行的 title 字段，存的是解码后的文字
  return { title: m[1].replace(/&amp;/g, "&"), body: m[2] };
}

const enabled = process.env.GENERATE_POLICY_SEED === "1";

describe.runIf(enabled)("generate policy seed", () => {
  it("writes the migration", () => {
    expect(readdirSync(MIGRATIONS).some((f) => f.endsWith("__search__policy_pages.sql"))).toBe(false);
    const pages: string[] = [];
    const versions: string[] = [];
    POLICY_SEED_ORDER.forEach((slug, i) => {
      const id = 580100 + i + 1;
      const t = toTemplate(createElement(STATIC_POLICIES[slug], { legal: SENTINEL_LEGAL }));
      pages.push(`  (${id}, ${sql(slug)}, 'POLICY', ${sql(t.title)}, 'Policies', ${(i + 1) * 10}, 'PUBLISHED', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))`);
      versions.push(
        `  (${id}01, ${id}, 1, ${sql(t.title)},\n   ${sql(t.body)},\n   'Migrated from the static page, text unchanged', '2026-11-04 12:00:00.000', 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))`,
      );
    });
    const out = [
      "-- 归属：search（内容管理子模块）。政策页进 CMS（管理后台 #15，变更 iteration-5 #520）：由 buyer-web 的 policy-seed.generate.test.tsx 从静态页生成，不手改。",
      "-- 正文逐字等于静态页（对比测试 policy-cms.test.tsx、PolicyPageIntegrationTest）。effective_at 取静态页的 Last updated（2026-11-04，洛杉矶），不是迁移当天。",
      "INSERT INTO cms_page (id, slug, type, title, category, sort_order, status, version, created_by, created_at, updated_at) VALUES",
      `${pages.join(",\n")};`,
      "",
      "INSERT INTO cms_page_version (id, page_id, version_no, title, body, change_summary, effective_at, status, published_by, published_at, created_by, created_at, updated_at) VALUES",
      `${versions.join(",\n")};`,
      "",
    ].join("\n");
    writeFileSync(resolve(MIGRATIONS, FILE), out, "utf8");
  });
});

describe.skipIf(enabled)("generate policy seed (disabled)", () => {
  it("is skipped unless GENERATE_POLICY_SEED=1", () => expect(enabled).toBe(false));
});
