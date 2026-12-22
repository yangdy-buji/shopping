import { readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { LegalShell } from "@/components/legal/legal-page";
import { LEGAL_LAST_UPDATED, POLICY_FACTS } from "@/lib/legal";
import { formatPolicyDate, POLICY_ATTRS, POLICY_LEGAL_VARS, POLICY_TAGS, renderPolicyTemplate } from "@/lib/policy-template";
import { DEFAULT_LEGAL_IDENTITY, type LegalIdentity } from "@/lib/site";
import { PolicyPage } from "./policy-page";
import { POLICY_SEED_ORDER, STATIC_POLICIES } from "./policy-seed";
import { RETURNS_LAST_UPDATED } from "./static/returns";
import { SHIPPING_LAST_UPDATED } from "./static/shipping";

const fetchMock = vi.hoisted(() => vi.fn());
vi.mock("@/lib/api", () => ({ serverFetchPublic: fetchMock }));

const REPO = resolve(__dirname, "../../../../..");
const MIGRATIONS = resolve(REPO, "db/migration");
const SEED_FILE = readdirSync(MIGRATIONS).find((f) => f.endsWith("__search__policy_pages.sql"))!;
const SEED_SQL = readFileSync(resolve(MIGRATIONS, SEED_FILE), "utf8");
/** 政策页的全部迁移：首版种子 + 之后单页新增的版本（如配送政策第 2 版 __search__policy_shipping_v2.sql，变更 iteration-5 #679）。 */
const POLICY_SQL = readdirSync(MIGRATIONS)
  .filter((f) => /__search__policy_.*\.sql$/.test(f))
  .sort()
  .map((f) => readFileSync(resolve(MIGRATIONS, f), "utf8"))
  .join("\n");
/** 品牌改名迁移（变更 iteration-5 #640）：在种子之上把正文的 Yuanyuan 换成 VS Mall。 */
const RENAME_FILE = readdirSync(MIGRATIONS).find((f) => f.endsWith("__search__vsmall_policy_rename.sql"));
const RENAME_SQL = RENAME_FILE ? readFileSync(resolve(MIGRATIONS, RENAME_FILE), "utf8") : "";
/** 美国站品牌再改名迁移（2026-12-17）：在上一步之上把 VS Mall 换成 VS Goods。 */
const RENAME2_FILE = readdirSync(MIGRATIONS).find((f) => f.endsWith("__search__vsgoods_policy_rename.sql"));
const RENAME2_SQL = RENAME2_FILE ? readFileSync(resolve(MIGRATIONS, RENAME2_FILE), "utf8") : "";

/** 从迁移脚本读回该页最新的版本（反转义），比较的是真正进库、买家当前看到的内容。 */
function seedOf(slug: string) {
  const page = new RegExp(String.raw`\((\d+), '${slug}', 'POLICY', `).exec(SEED_SQL);
  if (!page) throw new Error(`no seed for ${slug}`);
  const rows = [
    ...POLICY_SQL.matchAll(new RegExp(String.raw`[( ]\d+, ${page[1]}, (\d+), '((?:[^']|'')*)',\n   '((?:[^']|'')*)',\n   '[^']*',(?: \d,)? '([^']*)'`, "g")),
  ];
  if (!rows.length) throw new Error(`no version for ${slug}`);
  const row = rows.reduce((a, b) => (Number(b[1]) > Number(a[1]) ? b : a));
  const un = (s: string) => s.replace(/''/g, "'").replace(/\\\\/g, "\\");
  // 改名迁移在种子之上替换品牌名：比较的是改名后进库的内容
  const body = un(row[3]);
  const renamed1 = RENAME_SQL.includes("REPLACE(body, 'Yuanyuan', 'VS Mall')") ? body.replaceAll("Yuanyuan", "VS Mall") : body;
  const renamed = RENAME2_SQL.includes("REPLACE(body, 'VS Mall', 'VS Goods')") ? renamed1.replaceAll("VS Mall", "VS Goods") : renamed1;
  return { version: Number(row[1]), title: un(row[2]), body: renamed, effectiveAt: `${row[4].replace(" ", "T")}Z` };
}

const IDENTITIES: [string, LegalIdentity][] = [
  ["默认主体，无地址", DEFAULT_LEGAL_IDENTITY],
  ["默认主体，有地址", { ...DEFAULT_LEGAL_IDENTITY, address: "30 N Gould St Ste N, Sheridan, WY 82801" }],
  ["换主体（证明没有写死），含需转义字符", { entityName: "Acme & Sons <LLC>", contactEmail: "legal+x@acme.example", address: '1 "Main" St' }],
];

describe("政策页 CMS 种子与静态页逐字一致", () => {
  for (const slug of POLICY_SEED_ORDER) {
    for (const [label, legal] of IDENTITIES) {
      it(`${slug} / ${label}`, () => {
        const seed = seedOf(slug);
        const fromStatic = renderToStaticMarkup(createElement(STATIC_POLICIES[slug], { legal }));
        const fromCms = renderToStaticMarkup(
          <LegalShell title={seed.title} lastUpdated={formatPolicyDate(seed.effectiveAt)}>
            {renderPolicyTemplate(seed.body, { legal, facts: POLICY_FACTS })}
          </LegalShell>,
        );
        expect(fromCms).toBe(fromStatic);
      });
    }
  }

  it("Last updated 来自种子版本的生效日，与静态常量相同", () => {
    for (const slug of POLICY_SEED_ORDER) {
      const want = slug === "shipping" ? SHIPPING_LAST_UPDATED : slug === "returns" ? RETURNS_LAST_UPDATED : LEGAL_LAST_UPDATED;
      expect(formatPolicyDate(seedOf(slug).effectiveAt)).toBe(want);
    }
  });

  it("中国站按站点语言显示生效日（cn-#71）", () => {
    expect(formatPolicyDate("2026-12-13T08:00:00Z", "Asia/Shanghai", "zh-CN")).toBe("2026年12月13日");
  });

  it("配送政策是第 4 版、退货政策是第 3 版，其余是第 2 版（#679 官网口径；#804 履约措辞；上线前法律预审 V202612229906）", () => {
    const latest: Record<string, number> = { shipping: 4, returns: 3 };
    for (const slug of POLICY_SEED_ORDER) expect(seedOf(slug).version).toBe(latest[slug] ?? 2);
    const body = seedOf("shipping").body;
    for (const s of ["$5.95", "$75", "$14.95", "1–3 business days", "3–7 business days", "2–3 business days", "{{F.returnWindowDays}}"]) {
      expect(body).toContain(s);
    }
    expect(body).not.toContain("from the weight of your items");
  });

  it("决定 A4（3PL 发货，变更 iteration-5 #804）：买家看到的政策正文不宣称自营仓", () => {
    expect(seedOf("shipping").body).toContain("We ship from U.S. fulfillment centers to addresses in the United States.");
    for (const slug of POLICY_SEED_ORDER) {
      expect(seedOf(slug).body, slug).not.toMatch(/own (U\.S\. )?warehouse|our warehouse/i);
    }
  });

  it("种子不含运营主体、邮箱等写死的值（都在渲染时插值）", () => {
    expect(POLICY_SQL).not.toContain("VoyageSeek");
    expect(POLICY_SQL).not.toContain("voyageseekllc.com");
    expect(SEED_SQL).toContain("{{legal.entityName}}");
    expect(SEED_SQL).toContain("{{F.returnWindowDays}}");
    expect(SEED_SQL).toContain("<contact-email");
  });

  it("POLICY_FACTS 改值后 CMS 页跟着变（动态值没有写进库）", () => {
    const seed = seedOf("returns");
    const facts = { ...POLICY_FACTS, returnWindowDays: 45 };
    const html = renderToStaticMarkup(<>{renderPolicyTemplate(seed.body, { legal: DEFAULT_LEGAL_IDENTITY, facts })}</>);
    expect(html).toContain("<strong>45 days</strong>");
    expect(html).not.toContain("<strong>30 days</strong> from delivery");
  });
});

describe("白名单前后端一致", () => {
  const allow = JSON.parse(readFileSync(resolve(REPO, "modules/search/src/main/resources/cms/policy-template-allowlist.json"), "utf8"));
  it("标签、属性、占位符与后端校验同一份", () => {
    expect([...POLICY_TAGS].sort()).toEqual([...allow.tags].sort());
    expect([...POLICY_ATTRS].sort()).toEqual([...allow.attributes].sort());
    expect([...POLICY_LEGAL_VARS].sort()).toEqual([...allow.legal].sort());
    expect(Object.keys(POLICY_FACTS).sort()).toEqual([...allow.facts].sort());
  });
});

describe("模板拒绝不安全内容", () => {
  const ctx = { legal: DEFAULT_LEGAL_IDENTITY, facts: POLICY_FACTS };
  const BAD: [string, string][] = [
    ["script", "<script>alert(1)</script>"],
    ["iframe", '<iframe src="https://x.example"></iframe>'],
    ["事件属性", '<p onclick="alert(1)">x</p>'],
    ["style 属性", '<p style="color:red">x</p>'],
    ["javascript 链接", '<a href="javascript:alert(1)">x</a>'],
    ["大小写绕过", '<a href="JaVaScRiPt:alert(1)">x</a>'],
    ["协议相对", '<a href="//evil.example">x</a>'],
    ["控制字符", '<a href="/\t/evil.example">x</a>'],
    ["规范化后协议相对", '<a href="/.//evil.example">x</a>'],
    ["data 链接", '<a href="data:text/html,x">x</a>'],
    ["未知占位符", "<p>{{F.nope}}</p>"],
    ["原型链占位符", "<p>{{F.constructor}}</p>"],
    ["未知站点变量", "<p>{{legal.secret}}</p>"],
    ["表达式占位符", "<p>{{constructor.constructor}}</p>"],
    ["未闭合", "<p>x"],
    ["错误闭合", "<p>x</div>"],
    ["单引号属性", "<a href='/x'>x</a>"],
    ["注释", "<!-- x --><p>x</p>"],
    ["未知实体", "<p>&#123;</p>"],
    ["联系邮箱带子节点", '<contact-email subject="a">x</contact-email>'],
    ["href 放在非链接", '<p href="/x">x</p>'],
    ["tabindex 非 0", '<div tabindex="5">x</div>'],
  ];
  for (const [name, body] of BAD) {
    it(name, () => expect(() => renderPolicyTemplate(body, ctx)).toThrow());
  }
});

describe("PolicyPage 回退", () => {
  const legal = DEFAULT_LEGAL_IDENTITY;
  beforeEach(() => {
    fetchMock.mockReset();
    vi.spyOn(console, "error").mockImplementation(() => undefined);
  });
  const render = async () => renderToStaticMarkup(await PolicyPage({ slug: "accessibility", legal, fallback: <p>STATIC</p> }));

  it("正常：显示 CMS 版本，Last updated 随版本变", async () => {
    fetchMock.mockResolvedValue({ slug: "accessibility", title: "New", body: "<p>CMS {{legal.entityName}}</p>", versionNo: 2, effectiveAt: "2027-02-03T20:00:00Z" });
    const html = await render();
    expect(html).toContain("CMS VoyageSeek LLC");
    expect(html).toContain("Last updated: February 3, 2027");
    expect(html).not.toContain("STATIC");
  });
  it("后端失败：回退静态", async () => {
    fetchMock.mockRejectedValue(new Error("down"));
    expect(await render()).toBe("<p>STATIC</p>");
    expect(console.error).toHaveBeenCalledWith(expect.stringContaining("reason=unavailable"));
  });
  it("模板不合法：回退静态", async () => {
    fetchMock.mockResolvedValue({ title: "T", body: "<script>x</script>", versionNo: 3, effectiveAt: "2027-02-03T20:00:00Z" });
    expect(await render()).toBe("<p>STATIC</p>");
    expect(console.error).toHaveBeenCalledWith(expect.stringContaining("reason=invalid-template"));
  });
  it("响应缺字段：回退静态", async () => {
    fetchMock.mockResolvedValue({ legalPages: true });
    expect(await render()).toBe("<p>STATIC</p>");
  });
  it("生效时间不合法：回退静态", async () => {
    fetchMock.mockResolvedValue({ title: "T", body: "<p>x</p>", versionNo: 3, effectiveAt: "bad" });
    expect(await render()).toBe("<p>STATIC</p>");
  });
  it("按标签缓存，发布时可失效", async () => {
    fetchMock.mockResolvedValue({ title: "T", body: "<p>x</p>", versionNo: 3, effectiveAt: "2027-02-03T20:00:00Z" });
    await render();
    expect(fetchMock).toHaveBeenCalledWith("/api/buyer/v1/policies/accessibility", { next: { revalidate: 60, tags: ["cms:policy:accessibility"] } });
  });
});
