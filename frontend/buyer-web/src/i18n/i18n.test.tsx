import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { createTranslator, IntlErrorCode } from "next-intl";
import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import enUS from "../../messages/en-US.json";
import zhCN from "../../messages/zh-CN.json";
import { DEFAULT_LOCALE, MULTI_LOCALE, SUPPORTED_LOCALES } from "./config";
import { loadMessages, mergeMessages, pickMessages, withBrand } from "./messages";
import { GLOBAL_NAMESPACES, ROUTE_NAMESPACES } from "./scopes";
import { negotiateLocale, parseAcceptLanguage } from "./negotiate";
import { resolveRequestLocale } from "./request";
import { codeText } from "./types";
import { formatBusinessDate, formatDate, formatDateTime, formatNumber } from "@/lib/format";
import { testT } from "@/test/i18n";

type Tree = { [k: string]: string | Tree };

function leaves(tree: Tree, prefix = ""): [string, string][] {
  return Object.entries(tree).flatMap(([k, v]) => (typeof v === "string" ? [[prefix + k, v] as [string, string]] : leaves(v, `${prefix}${k}.`)));
}

/** ICU 占位名（{name}、{name, plural, …}）与标签名（<tag>）。 */
function slots(message: string): string[] {
  const names = [...message.matchAll(/\{\s*([A-Za-z0-9_]+)\s*[,}]/g)].map((m) => m[1]);
  const tags = [...message.matchAll(/<([A-Za-z0-9_]+)>/g)].map((m) => `<${m[1]}>`);
  return [...new Set([...names, ...tags])].sort();
}

describe("语言配置与协商（与后端 AcceptHeaderLocaleResolver 同规则）", () => {
  it("默认语言是列表第一个；一期只有 en-US，不读请求头", async () => {
    expect(SUPPORTED_LOCALES[0]).toBe(DEFAULT_LOCALE);
    expect(DEFAULT_LOCALE).toBe("en-US");
    expect(MULTI_LOCALE).toBe(false);
    await expect(resolveRequestLocale()).resolves.toBe("en-US");
    const config = (await import("./request")).default as unknown as () => Promise<{ locale: string; messages: unknown }>;
    // 文案里的 {siteBrand} 换成站点品牌名（设置接口取不到时为构建期站点的缺省，美国站 VS Goods）
    await expect(config()).resolves.toEqual({ locale: "en-US", messages: withBrand(enUS, "VS Goods") });
  });

  it("Cookie 优先；其次 Accept-Language 精确匹配，再其次同语言无地区的条目；都没有用默认", () => {
    const supported = ["en-US", "es", "zh-CN"] as const;
    expect(negotiateLocale(supported, "zh-CN,en;q=0.5", "es")).toBe("es");
    expect(negotiateLocale(supported, "zh-cn,en;q=0.5", "xx")).toBe("zh-CN");
    expect(negotiateLocale(supported, "es-MX,zh-CN;q=0.8")).toBe("zh-CN");
    expect(negotiateLocale(supported, "es-MX,fr;q=0.8")).toBe("es");
    // en-GB 不匹配 en-US（后端同样只回退到“同语言且不带地区”的条目）
    expect(negotiateLocale(supported, "en-GB")).toBe("en-US");
    expect(negotiateLocale(supported, undefined, undefined)).toBe("en-US");
  });

  it("多语言时按 Cookie 与 Accept-Language 协商（加第二种语言后的路径）", async () => {
    vi.resetModules();
    vi.doMock("./config", async (orig) => ({ ...(await orig<typeof import("./config")>()), MULTI_LOCALE: true, SUPPORTED_LOCALES: ["en-US", "es"] }));
    let cookie: string | undefined;
    vi.doMock("next/headers", () => ({
      headers: async () => new Headers({ "accept-language": "es-MX,en;q=0.5" }),
      cookies: async () => ({ get: () => (cookie ? { value: cookie } : undefined) }),
    }));
    try {
      const { resolveRequestLocale: resolve } = await import("./request");
      await expect(resolve()).resolves.toBe("es");
      cookie = "en-US";
      await expect(resolve()).resolves.toBe("en-US");
    } finally {
      vi.doUnmock("./config");
      vi.doUnmock("next/headers");
      vi.resetModules();
    }
  });

  it("中国站构建（SHOP_SITE_LOCALE=zh-CN）的默认语言加载中文文案", async () => {
    vi.resetModules();
    vi.stubEnv("SHOP_SITE_LOCALE", "zh-CN");
    try {
      const config = await import("./config");
      const { loadMessages: load } = await import("./messages");
      expect(config.DEFAULT_LOCALE).toBe("zh-CN");
      const zh = await load(config.DEFAULT_LOCALE);
      expect(zh.account.loginForm.signInOrCreateAn).toBe("登录或注册");
    } finally {
      vi.unstubAllEnvs();
      vi.resetModules();
    }
  });

  it("Accept-Language 按 q 值排序，去掉 q=0 与通配符", () => {
    expect(parseAcceptLanguage("fr;q=0.3, de, *;q=0.1, ja;q=0, es;q=0.8")).toEqual(["de", "es", "fr"]);
    expect(parseAcceptLanguage("")).toEqual([]);
    expect(parseAcceptLanguage("en;q=abc")).toEqual([]);
  });
});

describe("文案资源", () => {
  it("每条 en-US 文案都是合法的 ICU MessageFormat", () => {
    const invalid: string[] = [];
    const t = createTranslator({
      locale: DEFAULT_LOCALE,
      messages: enUS,
      onError: (e) => {
        if (e.code === IntlErrorCode.INVALID_MESSAGE) invalid.push(e.message);
      },
      getMessageFallback: () => "",
    });
    for (const [key] of leaves(enUS as Tree)) {
      try {
        t.markup(key as never, {} as never);
      } catch {
        // 缺参数的格式化错误不算（这里只校验语法）
      }
    }
    expect(invalid).toEqual([]);
  });

  it("其他语言文件：key 都在 en-US 里，占位与标签一致（缺的 key 回退英文）", () => {
    const dir = join(__dirname, "../../messages");
    const base = new Map(leaves(enUS as Tree));
    const problems: string[] = [];
    for (const file of readdirSync(dir).filter((f) => f.endsWith(".json") && f !== "en-US.json")) {
      const other = JSON.parse(readFileSync(join(dir, file), "utf8")) as Tree;
      for (const [key, msg] of leaves(other)) {
        const en = base.get(key);
        if (en === undefined) problems.push(`${file}: ${key} 不在 en-US.json`);
        else if (slots(en).join() !== slots(msg).join()) problems.push(`${file}: ${key} 占位不一致`);
      }
    }
    expect(problems).toEqual([]);
  });

  it("其他语言按英文补齐；按命名空间挑选下发给客户端的文案", async () => {
    const merged = mergeMessages({ a: { x: "X", y: "Y" }, b: "B" }, { a: { x: "X2" } });
    expect(merged).toEqual({ a: { x: "X2", y: "Y" }, b: "B" });
    const all = await loadMessages(DEFAULT_LOCALE);
    expect(all).toBe(enUS);
    const picked = pickMessages(all, ["common", "trade.cartView", "nope.missing"]) as Tree;
    expect(Object.keys(picked).sort()).toEqual(["common", "trade"]);
    expect(Object.keys(picked.trade as Tree)).toEqual(["cartView"]);
  });

  it("路由级 Provider：根布局的全站命名空间加该路由登记的命名空间", async () => {
    const { ScopedMessages } = await vi.importActual<typeof import("./scoped-messages")>("./scoped-messages");
    const el = (await ScopedMessages({ route: "cart", children: <p>cart page</p> })) as React.ReactElement<{ messages: Tree; locale: string }>;
    expect(el.props.locale).toBe("en-US");
    expect(Object.keys(el.props.messages.trade as Tree).sort()).toEqual([...ROUTE_NAMESPACES.cart].filter((n) => n.startsWith("trade.")).map((n) => n.slice(6)).sort());
    expect(el.props.messages.common).toBeDefined();
    expect((el.props.messages.trade as Tree).ordersView).toBeUndefined();
    render(el);
    expect(screen.getByText("cart page")).toBeTruthy();
  });

  it("每个路由的客户端组件（\"use client\" 及其依赖）用到的命名空间都已登记（i18n/scopes.ts）", () => {
    const root = join(__dirname, "..");
    const files = new Map<string, string>();
    (function walk(dir: string) {
      for (const f of readdirSync(dir, { withFileTypes: true })) {
        const p = join(dir, f.name);
        if (f.isDirectory()) walk(p);
        else if (/\.tsx?$/.test(f.name) && !/\.test\./.test(f.name)) files.set(p, readFileSync(p, "utf8"));
      }
    })(root);
    const resolve = (spec: string, from: string) => {
      const base = spec.startsWith("@/") ? join(root, spec.slice(2)) : spec.startsWith(".") ? join(from, "..", spec) : null;
      if (!base) return null;
      return [".tsx", ".ts", "/index.tsx", "/index.ts"].map((e) => base + e).find((p) => files.has(p)) ?? null;
    };
    /** 从入口（服务端）出发，遇到 "use client" 后它及其传递依赖都是客户端组件；返回它们用到的命名空间。 */
    const clientNamespaces = (entries: string[]) => {
      const seen = new Set<string>();
      const client = new Set<string>();
      const todo = entries.map((e) => [e, false] as [string, boolean]);
      while (todo.length) {
        const [f, parentClient] = todo.pop()!;
        const inside = parentClient || /^\s*["']use client/.test(files.get(f)!);
        if (seen.has(`${f}|${inside}`)) continue;
        seen.add(`${f}|${inside}`);
        if (inside) client.add(f);
        for (const m of files.get(f)!.matchAll(/from "([^"]+)"/g)) {
          const r = resolve(m[1], f);
          if (r) todo.push([r, inside]);
        }
      }
      return new Set([...client].flatMap((f) => [...files.get(f)!.matchAll(/(?:useTranslations|getTranslations)\("([^"]+)"\)/g)].map((m) => m[1])));
    };
    const app = join(root, "app");
    const global = new Set<string>(GLOBAL_NAMESPACES);
    const problems: string[] = [];
    const check = (route: string, entries: string[], allowed: Set<string>) => {
      for (const ns of clientNamespaces(entries)) if (!allowed.has(ns)) problems.push(`${route}: ${ns}`);
    };
    check("(根布局)", ["layout.tsx", "not-found.tsx", "error.tsx", "loading.tsx"].map((f) => join(app, f)).filter((f) => files.has(f)), global);
    check("home", [join(app, "page.tsx")], new Set([...global, ...ROUTE_NAMESPACES.home]));
    for (const d of readdirSync(app, { withFileTypes: true }).filter((e) => e.isDirectory())) {
      const entries = [...files.keys()].filter((f) => f.startsWith(join(app, d.name) + "/"));
      const routeNs = (ROUTE_NAMESPACES as Record<string, readonly string[]>)[d.name] ?? [];
      if (routeNs.length && !files.has(join(app, d.name, "layout.tsx"))) problems.push(`${d.name}: 缺 layout.tsx（ScopedMessages）`);
      check(d.name, entries, new Set([...global, ...routeNs]));
    }
    expect(problems).toEqual([]);
  });

  it("按后端码取文案：有资源用资源，否则回退", () => {
    const t = testT("lib.trade");
    expect(codeText(t, "status", "COMPLETED")).toBe("Delivered");
    expect(codeText(t, "status", "NEW_STATUS")).toBe("NEW_STATUS");
    expect(codeText(t, "status", "NEW_STATUS", "Fallback")).toBe("Fallback");
    expect(codeText(t, "status", undefined)).toBe("");
  });
});

describe("日期与数字按语言格式化", () => {
  it("与原来写死 en-US 的输出一致", () => {
    expect(formatDate("2026-11-04T20:00:00Z", "en-US", { month: "short", day: "numeric", year: "numeric", timeZone: "UTC" })).toBe("Nov 4, 2026");
    expect(formatDate(undefined, "en-US")).toBe("");
    expect(formatDateTime("2026-11-04T20:00:00Z", "en-US", { timeZone: "UTC", dateStyle: "medium" })).toBe("Nov 4, 2026");
    expect(formatDateTime(null, "en-US")).toBe("");
    expect(formatBusinessDate("2026-11-08", "en-US", { month: "short", day: "numeric" })).toBe("Nov 8");
    expect(formatBusinessDate("", "en-US")).toBe("");
    expect(formatNumber(1234.5, "en-US")).toBe("1,234.5");
  });

  it("换语言只换格式，不换取值", () => {
    expect(formatDate("2026-11-04T20:00:00Z", "es-US", { month: "long", day: "numeric", year: "numeric", timeZone: "UTC" })).toContain("2026");
    expect(formatNumber(1234.5, "de-DE")).toBe("1.234,5");
  });
});

describe("站点品牌占位（用户 2026-12-17：品牌按业务身份配置）", () => {
  it("{siteBrand} 换成品牌名并按 ICU 转义；卡品牌参数 {brand} 不动", () => {
    const m = withBrand({ a: { t: "{siteBrand} home", card: "{brand} ending in {last4}" }, b: "It can''t be bought on {siteBrand}" }, "Joe's {Shop}");
    expect(m).toEqual({ a: { t: "Joe''s Shop home", card: "{brand} ending in {last4}" }, b: "It can''t be bought on Joe''s Shop" });
  });

  it("中英文文案都用占位，不再写死品牌名", () => {
    const raw = JSON.stringify(enUS) + JSON.stringify(zhCN);
    expect(raw).not.toMatch(/VS (Mall|Goods)/);
    expect(JSON.stringify(enUS).split("{siteBrand}").length).toBe(JSON.stringify(zhCN).split("{siteBrand}").length);
  });
});
