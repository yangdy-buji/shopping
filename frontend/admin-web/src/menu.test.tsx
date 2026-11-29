import { describe, expect, it } from "vitest";
import { MENU, filterMenu, hasPermission, requiredPermission, withPassportConsole } from "./menu";

describe("filterMenu", () => {
  it("shows only menus the staff has permission for", () => {
    const menu = filterMenu(MENU, new Set(["trade:order:read"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "trade"]);
    expect(menu[1].children?.map((c) => c.key)).toEqual(["orders"]);
  });

  it("shows the price page under 商品 with product:price", () => {
    const menu = filterMenu(MENU, new Set(["product:price"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "product"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/prices"]);
  });

  it("shows the home config page to staff with cms:home", () => {
    const menu = filterMenu(MENU, new Set(["cms:home"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/cms/home"]);
  });

  it("shows warehouse pages with inventory:warehouse and freight templates with fulfillment:setting", () => {
    const wh = filterMenu(MENU, new Set(["inventory:warehouse"]));
    expect(wh.map((m) => m.key)).toEqual(["dashboard", "warehouse"]);
    expect(wh[1].children?.map((c) => c.path)).toEqual(["/warehouses", "/sourcing-rules"]);
    const freight = filterMenu(MENU, new Set(["fulfillment:setting"]));
    expect(freight[1].children?.map((c) => c.path)).toEqual(["/fulfillment/freight-templates", "/fulfillment/settings"]);
  });

  it("shows 流量分析 with analytics:read and 短链 with analytics:link under 营销与导购 (平台 SPI K3)", () => {
    const read = filterMenu(MENU, new Set(["analytics:read"]));
    expect(read.map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(read[1].children?.map((c) => c.path)).toEqual(["/analytics/traffic"]);
    const both = filterMenu(MENU, new Set(["analytics:read", "analytics:link"]));
    expect(both[1].children?.map((c) => c.path)).toEqual(["/analytics/traffic", "/analytics/short-links"]);
  });

  it("shows 社媒帖子、帖子效果、社媒账号、引流活动 under 营销与导购 with growth:read (平台 SPI G2、G4)", () => {
    const menu = filterMenu(MENU, new Set(["growth:read"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual([
      "/growth/posts",
      "/growth/posts/performance",
      "/growth/accounts",
      "/growth/campaigns",
    ]);
    expect(requiredPermission("/growth/posts/123")).toBe("growth:read");
  });

  it("shows 今日推荐、热度来源、上架复盘、AI 采纳率 under 智能选品 with selection:read (平台 SPI X1、X3、X4)", () => {
    const menu = filterMenu(MENU, new Set(["selection:read"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "selection"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual([
      "/selection/today",
      "/selection/sources",
      "/selection/reviews",
      "/selection/ai-stats",
    ]);
    expect(menu[1].children?.map((c) => c.label)).toEqual(["今日推荐", "热度来源", "上架复盘", "AI 采纳率与命中率"]);
    expect(requiredPermission("/selection/sources")).toBe("selection:read");
    expect(requiredPermission("/selection/today")).toBe("selection:read");
  });

  it("hides 今日推荐 without selection:read (平台 SPI X3)", () => {
    const menu = filterMenu(MENU, new Set(["product:offer", "selection:manage"]));
    expect(menu.map((m) => m.key)).not.toContain("selection");
    const paths = menu.flatMap((m) => m.children ?? []).map((c) => c.path);
    expect(paths).not.toContain("/selection/today");
  });

  it("shows 用户与风控 under 资金与风控 with risk:manage", () => {
    const menu = filterMenu(MENU, new Set(["risk:manage"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "finance-risk"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/risk"]);
  });

  it("shows 买家账号 under 资金与风控 with user:read (客服 has it without risk:manage)", () => {
    const menu = filterMenu(MENU, new Set(["user:read"]));
    expect(menu.map((m) => m.key)).toEqual(["dashboard", "finance-risk"]);
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/buyers"]);
  });

  it("shows 账本查询 under 资金与风控 with settlement:read", () => {
    const menu = filterMenu(MENU, new Set(["settlement:read", "risk:manage"]));
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/settlement/ledger", "/settlement/reports", "/settlement/reconciliation", "/risk"]);
  });

  it("shows 退款异常 under 资金与风控 with payment:refund:exception", () => {
    const menu = filterMenu(MENU, new Set(["payment:refund:exception"]));
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/payment/refund-exceptions"]);
  });

  it("shows 支付与退款 and 渠道对账 under 资金与风控 with payment:read", () => {
    const menu = filterMenu(MENU, new Set(["payment:read"]));
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/payment/ops", "/payment/reconcile"]);
  });

  it("shows 拒付 under 资金与风控 with payment:dispute", () => {
    const menu = filterMenu(MENU, new Set(["settlement:read", "payment:dispute"]));
    expect(menu[1].children?.map((c) => c.path)).toEqual(["/settlement/ledger", "/settlement/reports", "/settlement/reconciliation", "/payment/disputes"]);
  });

  it("shows 资金对账 only with supply:finance and 供应商索赔 only with supply:operate (平台 SPI S9)", () => {
    const finance = filterMenu(MENU, new Set(["supply:read", "supply:finance"]));
    const paths = finance.find((m) => m.key === "supply")?.children?.map((c) => c.path) ?? [];
    expect(paths).toContain("/supply/wallet-recon");
    expect(paths).not.toContain("/supply/claims");
    const ops = filterMenu(MENU, new Set(["supply:read", "supply:operate"]));
    const opsPaths = ops.find((m) => m.key === "supply")?.children?.map((c) => c.path) ?? [];
    expect(opsPaths).toContain("/supply/claims");
    expect(opsPaths).not.toContain("/supply/wallet-recon");
    const cs = filterMenu(MENU, new Set(["cs:read"]));
    expect(cs.map((m) => m.key)).not.toContain("supply");
    expect(requiredPermission("/supply/wallet-recon")).toBe("supply:finance");
    expect(requiredPermission("/supply/claims")).toBe("supply:operate");
  });

  it("shows 供应链 pages by supply:read and 人工采购单 only with supply:operate (平台 SPI S8)", () => {
    const supplyPages = ["/supply/purchase-orders", "/supply/exceptions", "/supply/catalog", "/supply/bindings", "/supply/suppliers", "/supply/carrier-mappings", "/supply/health"];
    const finance = filterMenu(MENU, new Set(["supply:read", "settlement:read"]));
    expect(finance.find((m) => m.key === "supply")?.children?.map((c) => c.path)).toEqual(supplyPages);
    const ops = filterMenu(MENU, new Set(["supply:read", "supply:manage", "supply:operate"]));
    expect(ops.find((m) => m.key === "supply")?.children?.map((c) => c.path)).toContain("/supply/manual-orders");
    // 客服（无供应链权限点）看不到整个分组，直接打开地址时按菜单权限拦（403 页）
    const cs = filterMenu(MENU, new Set(["cs:case", "aftersale:handle", "trade:order:read", "user:read"]));
    expect(cs.map((m) => m.key)).not.toContain("supply");
    expect(requiredPermission("/supply/health")).toBe("supply:read");
    expect(requiredPermission("/supply/manual-orders")).toBe("supply:operate");
  });

  it("shows B2B 贸易 pages by b2b permissions: 知识库 for listing or kb, 站点发布 only with b2b:publish (B2B T7)", () => {
    const sales = filterMenu(MENU, new Set(["b2b:listing"]));
    expect(sales.find((m) => m.key === "b2b")?.children?.map((c) => c.path)).toEqual(["/b2b/listings", "/b2b/categories", "/b2b/kb"]);
    const kbOnly = filterMenu(MENU, new Set(["b2b:kb"]));
    expect(kbOnly.find((m) => m.key === "b2b")?.children?.map((c) => c.path)).toEqual(["/b2b/kb"]);
    const lead = filterMenu(MENU, new Set(["b2b:listing", "b2b:kb", "b2b:publish"]));
    expect(lead.find((m) => m.key === "b2b")?.children?.map((c) => c.path)).toEqual(["/b2b/listings", "/b2b/categories", "/b2b/kb", "/b2b/publish", "/b2b/publish/redirects"]);
    // 在线聊天（步 3 T12）：坐席与管理看在线接待，聊天设置只给管理；排在组内末尾
    const agent = filterMenu(MENU, new Set(["b2b:listing", "chat:agent"]));
    expect(agent.find((m) => m.key === "b2b")?.children?.map((c) => c.path).at(-1)).toBe("/chat/desk");
    const chatLead = filterMenu(MENU, new Set(["b2b:publish", "chat:agent", "chat:manage"]));
    expect(chatLead.find((m) => m.key === "b2b")?.children?.map((c) => c.path).slice(-2)).toEqual(["/chat/desk", "/chat/settings"]);
    expect(requiredPermission("/chat/desk")).toBe("chat:agent|chat:manage");
    expect(requiredPermission("/chat/settings")).toBe("chat:manage");
    const none = filterMenu(MENU, new Set(["cs:case"]));
    expect(none.map((m) => m.key)).not.toContain("b2b");
    expect(requiredPermission("/b2b/publish")).toBe("b2b:publish");
    expect(requiredPermission("/b2b/listings")).toBe("b2b:listing");
    expect(requiredPermission("/b2b/kb")).toBe("b2b:listing|b2b:kb");
  });

  it("shows 商机 first for opportunity staff and 分派规则 last only for leads (B2B 步 2 T8)", () => {
    const b2b = (...p: string[]) => filterMenu(MENU, new Set(p)).find((m) => m.key === "b2b")?.children?.map((c) => c.path);
    expect(b2b("b2b:listing", "b2b:opportunity", "b2b:contact")).toEqual(["/b2b/opportunities", "/b2b/companies", "/b2b/listings", "/b2b/categories", "/b2b/kb"]);
    expect(b2b("b2b:opportunity-lead")).toEqual(["/b2b/opportunities", "/b2b/companies", "/b2b/assign-rules", "/b2b/reports"]);
    expect(b2b("b2b:listing", "b2b:kb", "b2b:publish", "b2b:opportunity", "b2b:opportunity-lead")).toEqual([
      "/b2b/opportunities",
      "/b2b/companies",
      "/b2b/listings",
      "/b2b/categories",
      "/b2b/kb",
      "/b2b/publish",
      "/b2b/publish/redirects",
      "/b2b/assign-rules",
      "/b2b/reports",
    ]);
    expect(requiredPermission("/b2b/opportunities/OP-8K2F0001")).toBe("b2b:opportunity|b2b:opportunity-lead");
    expect(requiredPermission("/b2b/companies/901")).toBe("b2b:opportunity|b2b:opportunity-lead");
    expect(requiredPermission("/b2b/assign-rules")).toBe("b2b:opportunity-lead");
    expect(requiredPermission("/b2b/reports")).toBe("b2b:opportunity-lead");
  });

  it("hides parents whose children are all hidden", () => {
    const menu = filterMenu(MENU, new Set());
    expect(menu.map((m) => m.key)).toEqual(["dashboard"]);
  });

  it("treats * as all permissions", () => {
    const menu = filterMenu(MENU, new Set(["*"]));
    expect(menu.map((m) => m.key)).toEqual(MENU.map((m) => m.key));
  });
});

describe("requiredPermission（无权页面显示 403，变更 iteration-5 #770）", () => {
  it("取最长匹配的菜单项，详情页随列表页", () => {
    expect(requiredPermission("/orders")).toBe("trade:order:read");
    expect(requiredPermission("/privacy")).toBe("privacy:handle");
    expect(requiredPermission("/privacy/requests/PR-1")).toBe("privacy:handle");
    expect(requiredPermission("/privacy/consent-config")).toBe("privacy:handle");
    expect(requiredPermission("/cs/cases/CS1")).toBe("cs:case");
    expect(requiredPermission("/recalls/R1")).toBe("product:review");
    expect(requiredPermission("/listing/submissions/LS1")).toBe("listing:submission|product:review");
  });

  it("不在菜单里的页面不拦；路径前缀按段匹配", () => {
    expect(requiredPermission("/")).toBeUndefined();
    expect(requiredPermission("/account/password")).toBeUndefined();
    expect(requiredPermission("/403")).toBeUndefined();
    expect(requiredPermission("/ordersx")).toBeUndefined();
  });

  it("hasPermission：任一即可，* 为全部", () => {
    expect(hasPermission(undefined, new Set())).toBe(true);
    expect(hasPermission("a|b", new Set(["b"]))).toBe(true);
    expect(hasPermission("a", new Set(["*"]))).toBe(true);
    expect(hasPermission("a", new Set(["b"]))).toBe(false);
  });
});


describe("withPassportConsole（PASSPORT 模式，变更 5-#785）", () => {
  it("uses the environment's Passport app key (staging is shopping-staging)", () => {
    const menu = withPassportConsole(MENU, "https://passport.example.test", "shopping-staging");
    const system = menu.find((m) => m.key === "system")!;
    expect(system.children!.find((c) => c.key === "accounts")!.href).toBe("https://passport.example.test/apps/shopping-staging/members");
    expect(system.children!.find((c) => c.key === "roles")!.href).toBe("https://passport.example.test/apps/shopping-staging/roles");
  });

  it("system menu links to passport console", () => {
    const menu = withPassportConsole(MENU, "https://passport.example.test/");
    const system = menu.find((m) => m.key === "system")!;
    const accounts = system.children!.find((c) => c.key === "accounts")!;
    const roles = system.children!.find((c) => c.key === "roles")!;
    expect(accounts).toMatchObject({ href: "https://passport.example.test/apps/shopping/members", permission: "passport:members:manage" });
    expect(roles).toMatchObject({ href: "https://passport.example.test/apps/shopping/roles", permission: "passport:roles:manage" });
    expect(accounts.path).toBeUndefined();
    expect(filterMenu(menu, new Set(["passport:roles:manage"])).find((m) => m.key === "system")!.children!.map((c) => c.key)).toEqual(["roles"]);
    expect(filterMenu(menu, new Set(["system:account"])).find((m) => m.key === "system")).toBeUndefined();
    // 直接打开 /system/accounts、/system/roles（书签等）：按 Passport 权限码放行，进页看到“已迁到 Passport 管理”
    expect(requiredPermission("/system/accounts", menu)).toBe("passport:members:manage");
    expect(requiredPermission("/system/roles", menu)).toBe("passport:roles:manage");
    expect(requiredPermission("/system/audit", menu)).toBe("system:audit");
    expect(requiredPermission("/system/accounts")).toBe("system:account");
    // 原菜单不变（LOCAL 模式照旧）
    expect(MENU.find((m) => m.key === "system")!.children!.find((c) => c.key === "accounts")!.path).toBe("/system/accounts");
  });
});
