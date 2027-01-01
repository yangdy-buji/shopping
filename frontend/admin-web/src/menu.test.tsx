import { describe, expect, it } from "vitest";
import { MENU, filterMenu, hasPermission, menuLocation, requiredPermission, withPassportPermissions, type MenuNode } from "./menu";

/** 去掉分组后的顶层项（工作台、待我处理与各子菜单）。 */
const tops = (menu: MenuNode[]) => menu.flatMap((m) => (m.group ? (m.children ?? []) : [m]));
/** 按 key 找子菜单（分组内）。 */
const sub = (menu: MenuNode[], key: string) => tops(menu).find((m) => m.key === key);
/** 某个子菜单下的路径。 */
const paths = (menu: MenuNode[], key: string) => sub(menu, key)?.children?.map((c) => c.path);
const leaves = (nodes: MenuNode[]): MenuNode[] => nodes.flatMap((n) => (n.children ? leaves(n.children) : [n]));

/**
 * 分组前（main 530cd0124）菜单的全部路径与进页所需权限：[路径, LOCAL 模式, PASSPORT 模式]。菜单重新分组（变更 iteration-5 #802）
 * 只搬位置，不增删路径、不改权限；改成站内只读视图（#803）后 PASSPORT 模式两项的权限码也不变。
 */
const BEFORE_REGROUP: [string, string | null, string | null][] = [
  ["/", null, null],
  ["/agent/inbox", "agent:inbox", "agent:inbox"],
  ["/categories", "product:category", "product:category"],
  ["/offers", "product:offer", "product:offer"],
  ["/prices", "product:price", "product:price"],
  ["/product-reviews", "product:review", "product:review"],
  ["/recalls", "product:review", "product:review"],
  ["/customer-reviews", "review:moderate|review:reply", "review:moderate|review:reply"],
  ["/listing/submissions", "listing:submission|product:review", "listing:submission|product:review"],
  ["/inventory", "inventory:adjust", "inventory:adjust"],
  ["/listing/inspection", "listing:submission|product:review|listing:inspection", "listing:submission|product:review|listing:inspection"],
  ["/listing/rules", "listing:rules", "listing:rules"],
  ["/tags", "ext:definition|ext:tag", "ext:definition|ext:tag"],
  ["/warehouses", "inventory:warehouse", "inventory:warehouse"],
  ["/sourcing-rules", "inventory:warehouse", "inventory:warehouse"],
  ["/cms/home", "cms:home", "cms:home"],
  ["/search-ops", "search:ops", "search:ops"],
  ["/promotion", "promotion:manage", "promotion:manage"],
  ["/cms/help", "cms:page", "cms:page"],
  ["/notification/templates", "notification:template", "notification:template"],
  ["/notification/send-log", "notification:log", "notification:log"],
  ["/privacy/consent-config", "privacy:handle", "privacy:handle"],
  ["/analytics/traffic", "analytics:read", "analytics:read"],
  ["/analytics/short-links", "analytics:link", "analytics:link"],
  ["/agent/assets", "agent:asset", "agent:asset"],
  ["/growth/posts", "growth:read", "growth:read"],
  ["/growth/posts/performance", "growth:read", "growth:read"],
  ["/growth/accounts", "growth:read", "growth:read"],
  ["/growth/campaigns", "growth:read", "growth:read"],
  ["/growth/group-sales", "growth:read", "growth:read"],
  ["/b2b/opportunities", "b2b:opportunity|b2b:opportunity-lead", "b2b:opportunity|b2b:opportunity-lead"],
  ["/b2b/companies", "b2b:opportunity|b2b:opportunity-lead", "b2b:opportunity|b2b:opportunity-lead"],
  ["/b2b/listings", "b2b:listing", "b2b:listing"],
  ["/b2b/categories", "b2b:listing", "b2b:listing"],
  ["/b2b/kb", "b2b:listing|b2b:kb", "b2b:listing|b2b:kb"],
  ["/b2b/publish", "b2b:publish", "b2b:publish"],
  ["/b2b/publish/redirects", "b2b:publish", "b2b:publish"],
  ["/b2b/assign-rules", "b2b:opportunity-lead", "b2b:opportunity-lead"],
  ["/b2b/reports", "b2b:opportunity-lead", "b2b:opportunity-lead"],
  ["/chat/desk", "chat:agent|chat:manage", "chat:agent|chat:manage"],
  ["/chat/settings", "chat:manage", "chat:manage"],
  ["/orders", "trade:order:read", "trade:order:read"],
  ["/trade/invoices", "trade:order:read", "trade:order:read"],
  ["/fulfillment/shipping", "fulfillment:ship", "fulfillment:ship"],
  ["/fulfillment/freight-templates", "fulfillment:setting", "fulfillment:setting"],
  ["/fulfillment/settings", "fulfillment:setting", "fulfillment:setting"],
  ["/fulfillment/pickups", "fulfillment:pickup", "fulfillment:pickup"],
  ["/fulfillment/instant", "fulfillment:pickup", "fulfillment:pickup"],
  ["/fulfillment/vouchers", "fulfillment:voucher:redeem", "fulfillment:voucher:redeem"],
  ["/fulfillment/credentials", "fulfillment:credential", "fulfillment:credential"],
  ["/merchant/stores", "merchant:store", "merchant:store"],
  ["/fulfillment/service-providers", "fulfillment:service:provider", "fulfillment:service:provider"],
  ["/fulfillment/service-catalog", "product:offer", "product:offer"],
  ["/fulfillment/work-orders", "fulfillment:service:dispatch", "fulfillment:service:dispatch"],
  ["/fulfillment/technician", "fulfillment:service:technician", "fulfillment:service:technician"],
  ["/supply/purchase-orders", "supply:read", "supply:read"],
  ["/supply/exceptions", "supply:read", "supply:read"],
  ["/supply/manual-orders", "supply:operate", "supply:operate"],
  ["/supply/catalog", "supply:read", "supply:read"],
  ["/supply/bindings", "supply:read", "supply:read"],
  ["/supply/suppliers", "supply:read", "supply:read"],
  ["/supply/carrier-mappings", "supply:read", "supply:read"],
  ["/supply/health", "supply:read", "supply:read"],
  ["/supply/claims", "supply:operate", "supply:operate"],
  ["/supply/wallet-recon", "supply:finance", "supply:finance"],
  ["/selection/today", "selection:read", "selection:read"],
  ["/selection/sources", "selection:read", "selection:read"],
  ["/selection/reviews", "selection:read", "selection:read"],
  ["/selection/ai-stats", "selection:read", "selection:read"],
  ["/aftersales", "aftersale:handle|aftersale:inspect", "aftersale:handle|aftersale:inspect"],
  ["/cs/cases", "cs:case", "cs:case"],
  ["/cs/compensations", "cs:compensation", "cs:compensation"],
  ["/cs/complaints", "cs:complaint|cs:ip_notice", "cs:complaint|cs:ip_notice"],
  ["/cs/settings", "cs:settings", "cs:settings"],
  ["/settlement/ledger", "settlement:read", "settlement:read"],
  ["/merchant/sellers", "merchant:manage|merchant:review", "merchant:manage|merchant:review"],
  ["/settlement/sellers", "settlement:read", "settlement:read"],
  ["/settlement/reports", "settlement:read", "settlement:read"],
  ["/settlement/reconciliation", "settlement:read", "settlement:read"],
  ["/payment/ops", "payment:read", "payment:read"],
  ["/payment/reconcile", "payment:read", "payment:read"],
  ["/payment/disputes", "payment:dispute", "payment:dispute"],
  ["/payment/refund-exceptions", "payment:refund:exception", "payment:refund:exception"],
  ["/payment/shipping-uploads", "payment:read", "payment:read"],
  ["/buyers", "user:read", "user:read"],
  ["/risk", "risk:manage", "risk:manage"],
  ["/settlement/tax", "tax:config", "tax:config"],
  ["/platform/extensions", "spi:read", "spi:read"],
  ["/platform/automation", "agent:policy", "agent:policy"],
  ["/platform/ai-usage", "agent:policy|report:dashboard", "agent:policy|report:dashboard"],
  ["/system/accounts", "system:account", "passport:members:manage"],
  ["/system/roles", "system:role", "passport:roles:manage"],
  ["/system/audit", "system:audit", "system:audit"],
  ["/system/config", "system:config", "system:config"],
  ["/system/open-api-keys", "open:manage", "open:manage"],
  ["/system/skill-releases", "listing:skill:release", "listing:skill:release"],
  ["/privacy", "privacy:handle", "privacy:handle"],
  ["/system/jobs", "system:job", "system:job"],
  ["/system/flows", "system:config", "system:config"],
];

describe("菜单重新分组（变更 iteration-5 #802）", () => {
  it("路径集合与分组前相同，每条路径（含详情页）进页所需权限不变", () => {
    const passport = withPassportPermissions(MENU);
    expect(leaves(MENU).map((n) => n.path).sort()).toEqual(BEFORE_REGROUP.map(([p]) => p).sort());
    for (const [path, local, pp] of BEFORE_REGROUP) {
      expect(requiredPermission(path) ?? null, path).toBe(local);
      expect(requiredPermission(path, passport) ?? null, `${path} (PASSPORT)`).toBe(pp);
      if (path !== "/") {
        expect(requiredPermission(path + "/X1") ?? null, `${path}/X1`).toBe(local);
        expect(requiredPermission(path + "/X1", passport) ?? null, `${path}/X1 (PASSPORT)`).toBe(pp);
      }
    }
  });

  it("五个分组，组内子菜单与顺序按批准的结构", () => {
    expect(MENU.map((g) => [g.label, g.group])).toEqual([
      ["零售运营", true],
      ["B2B 贸易", true],
      ["供应链与选品", true],
      ["资金与风控", true],
      ["平台与系统", true],
    ]);
    expect(MENU.map((g) => g.children!.map((c) => c.label))).toEqual([
      ["工作台", "待我处理", "交易", "客服", "商品", "库存与仓储", "营销与导购"],
      ["商机与客户", "在线接待", "站点内容"],
      ["供应链", "智能选品", "入驻商家"],
      ["资金与结算", "支付", "风控"],
      ["平台配置", "系统设置"],
    ]);
    const labels = (key: string) => sub(MENU, key)!.children!.map((c) => c.label);
    expect(labels("trade")).toEqual(["订单查询", "电子发票", "发货中心", "服务工单", "技师工单", "门店自提", "即时配送", "核销台", "凭证池", "运费模板", "物流与发货设置", "门店管理", "服务商管理", "服务商品配置"]);
    expect(labels("cs")).toEqual(["客服队列", "售后处理", "投诉与举报", "赔付单", "队列与时限"]);
    expect(labels("product")).toEqual(["商品管理", "价格管理", "商品审核", "发品提交记录", "商品巡检", "评价管理", "召回单", "类目与属性", "标签与扩展属性", "合规规则库"]);
    expect(labels("warehouse")).toEqual(["库存", "仓库管理", "选仓规则"]);
    expect(labels("merch")).toEqual(["营销活动与券", "首页配置", "搜索运营", "流量分析", "短链", "社媒帖子", "帖子效果", "社媒账号", "引流活动", "群选活动", "素材库", "帮助中心与政策页", "通知模板", "发送日志"]);
    expect(labels("b2b-crm")).toEqual(["商机", "采购商", "分派规则", "B2B 报表"]);
    expect(labels("b2b-chat")).toEqual(["在线接待", "聊天设置"]);
    expect(labels("b2b-site")).toEqual(["展示商品", "展示类目", "知识库", "站点发布", "站点跳转"]);
    expect(labels("supply")).toEqual(["采购单看板", "异常工单", "人工采购单", "货源选品", "商品绑定", "供应商与连接", "承运商映射", "连接健康", "供应商索赔", "资金对账"]);
    expect(labels("selection")).toEqual(["今日推荐", "热度来源", "上架复盘", "AI 采纳率与命中率"]);
    expect(labels("finance")).toEqual(["账本查询", "商家结算", "财务报表", "每日对账", "税务配置"]);
    expect(labels("payment")).toEqual(["支付与退款", "退款异常", "拒付", "渠道对账", "小程序发货信息上传"]);
    expect(labels("risk")).toEqual(["用户与风控", "买家账号"]);
    expect(labels("platform")).toEqual(["扩展与接入", "自动化级别", "AI 花费"]);
    expect(labels("system")).toEqual(["员工账号", "角色与权限", "审计日志", "参数与功能开关", "定时任务", "隐私与同意", "同意层", "发品协议 API Key", "发品技能包", "交易流程查看"]);
    expect(sub(MENU, "warehouse")!.children![0].path).toBe("/inventory");
  });

  it("分组内全部不可见时整组隐藏；分组标题不带权限", () => {
    expect(MENU.every((g) => g.permission === undefined)).toBe(true);
    const cs = filterMenu(MENU, new Set(["cs:case"]));
    expect(cs.map((g) => g.key)).toEqual(["grp-retail"]);
    const fin = filterMenu(MENU, new Set(["settlement:read"]));
    expect(fin.map((g) => g.key)).toEqual(["grp-retail", "grp-finance"]);
    expect(tops(fin).map((m) => m.key)).toEqual(["dashboard", "finance"]);
  });

  it("menuLocation：选中最长匹配项（详情页随列表页），展开所在子菜单，分组不算", () => {
    expect(menuLocation("/orders/O1", MENU)).toEqual({ selectedKey: "/orders", openKeys: ["trade"] });
    expect(menuLocation("/growth/posts/performance", MENU)).toEqual({ selectedKey: "/growth/posts/performance", openKeys: ["merch"] });
    expect(menuLocation("/privacy/consent-config", MENU)).toEqual({ selectedKey: "/privacy/consent-config", openKeys: ["system"] });
    expect(menuLocation("/", MENU)).toEqual({ selectedKey: "/", openKeys: [] });
    expect(menuLocation("/account/password", MENU)).toEqual({ openKeys: [] });
  });
});

describe("filterMenu", () => {
  it("shows only menus the staff has permission for", () => {
    const menu = filterMenu(MENU, new Set(["trade:order:read"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "trade"]);
    expect(sub(menu, "trade")?.children?.map((c) => c.key)).toEqual(["orders", "invoices"]);
  });

  it("shows the price page under 商品 with product:price", () => {
    const menu = filterMenu(MENU, new Set(["product:price"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "product"]);
    expect(paths(menu, "product")).toEqual(["/prices"]);
  });

  it("shows the home config page to staff with cms:home", () => {
    const menu = filterMenu(MENU, new Set(["cms:home"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(paths(menu, "merch")).toEqual(["/cms/home"]);
  });

  it("shows warehouse pages with inventory:warehouse and freight templates with fulfillment:setting", () => {
    const wh = filterMenu(MENU, new Set(["inventory:warehouse"]));
    expect(tops(wh).map((m) => m.key)).toEqual(["dashboard", "warehouse"]);
    expect(paths(wh, "warehouse")).toEqual(["/warehouses", "/sourcing-rules"]);
    const freight = filterMenu(MENU, new Set(["fulfillment:setting"]));
    expect(paths(freight, "trade")).toEqual(["/fulfillment/freight-templates", "/fulfillment/settings"]);
  });

  it("shows 流量分析 with analytics:read and 短链 with analytics:link under 营销与导购 (平台 SPI K3)", () => {
    const read = filterMenu(MENU, new Set(["analytics:read"]));
    expect(tops(read).map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(paths(read, "merch")).toEqual(["/analytics/traffic"]);
    const both = filterMenu(MENU, new Set(["analytics:read", "analytics:link"]));
    expect(paths(both, "merch")).toEqual(["/analytics/traffic", "/analytics/short-links"]);
  });

  it("shows 社媒帖子、帖子效果、社媒账号、引流活动 under 营销与导购 with growth:read (平台 SPI G2、G4)", () => {
    const menu = filterMenu(MENU, new Set(["growth:read"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "merch"]);
    expect(paths(menu, "merch")).toEqual([
      "/growth/posts",
      "/growth/posts/performance",
      "/growth/accounts",
      "/growth/campaigns",
      "/growth/group-sales",
    ]);
    expect(requiredPermission("/growth/posts/123")).toBe("growth:read");
  });

  it("shows 今日推荐、热度来源、上架复盘、AI 采纳率 under 智能选品 with selection:read (平台 SPI X1、X3、X4)", () => {
    const menu = filterMenu(MENU, new Set(["selection:read"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "selection"]);
    expect(paths(menu, "selection")).toEqual([
      "/selection/today",
      "/selection/sources",
      "/selection/reviews",
      "/selection/ai-stats",
    ]);
    expect(sub(menu, "selection")?.children?.map((c) => c.label)).toEqual(["今日推荐", "热度来源", "上架复盘", "AI 采纳率与命中率"]);
    expect(requiredPermission("/selection/sources")).toBe("selection:read");
    expect(requiredPermission("/selection/today")).toBe("selection:read");
  });

  it("hides 今日推荐 without selection:read (平台 SPI X3)", () => {
    const menu = filterMenu(MENU, new Set(["product:offer", "selection:manage"]));
    expect(tops(menu).map((m) => m.key)).not.toContain("selection");
    expect(leaves(menu).map((c) => c.path)).not.toContain("/selection/today");
  });

  it("shows 用户与风控 under 资金与风控 / 风控 with risk:manage", () => {
    const menu = filterMenu(MENU, new Set(["risk:manage"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "risk"]);
    expect(paths(menu, "risk")).toEqual(["/risk"]);
  });

  it("shows 买家账号 under 资金与风控 / 风控 with user:read (客服 has it without risk:manage)", () => {
    const menu = filterMenu(MENU, new Set(["user:read"]));
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard", "risk"]);
    expect(paths(menu, "risk")).toEqual(["/buyers"]);
  });

  it("shows 账本查询 under 资金与风控 / 资金与结算 with settlement:read", () => {
    const menu = filterMenu(MENU, new Set(["settlement:read", "risk:manage"]));
    expect(paths(menu, "finance")).toEqual(["/settlement/ledger", "/settlement/sellers", "/settlement/reports", "/settlement/reconciliation"]);
    expect(paths(menu, "risk")).toEqual(["/risk"]);
  });

  it("shows 退款异常 under 资金与风控 / 支付 with payment:refund:exception", () => {
    const menu = filterMenu(MENU, new Set(["payment:refund:exception"]));
    expect(paths(menu, "payment")).toEqual(["/payment/refund-exceptions"]);
  });

  it("shows 支付与退款 and 渠道对账 under 资金与风控 / 支付 with payment:read", () => {
    const menu = filterMenu(MENU, new Set(["payment:read"]));
    expect(paths(menu, "payment")).toEqual(["/payment/ops", "/payment/reconcile", "/payment/shipping-uploads"]);
  });

  it("shows 拒付 under 资金与风控 / 支付 with payment:dispute", () => {
    const menu = filterMenu(MENU, new Set(["settlement:read", "payment:dispute"]));
    expect(paths(menu, "finance")).toEqual(["/settlement/ledger", "/settlement/sellers", "/settlement/reports", "/settlement/reconciliation"]);
    expect(paths(menu, "payment")).toEqual(["/payment/disputes"]);
  });

  it("shows 资金对账 only with supply:finance and 供应商索赔 only with supply:operate (平台 SPI S9)", () => {
    const finance = filterMenu(MENU, new Set(["supply:read", "supply:finance"]));
    const financePaths = paths(finance, "supply") ?? [];
    expect(financePaths).toContain("/supply/wallet-recon");
    expect(financePaths).not.toContain("/supply/claims");
    const ops = filterMenu(MENU, new Set(["supply:read", "supply:operate"]));
    const opsPaths = paths(ops, "supply") ?? [];
    expect(opsPaths).toContain("/supply/claims");
    expect(opsPaths).not.toContain("/supply/wallet-recon");
    const cs = filterMenu(MENU, new Set(["cs:read"]));
    expect(tops(cs).map((m) => m.key)).not.toContain("supply");
    expect(requiredPermission("/supply/wallet-recon")).toBe("supply:finance");
    expect(requiredPermission("/supply/claims")).toBe("supply:operate");
  });

  it("shows 供应链 pages by supply:read and 人工采购单 only with supply:operate (平台 SPI S8)", () => {
    const supplyPages: (string | undefined)[] = ["/supply/purchase-orders", "/supply/exceptions", "/supply/catalog", "/supply/bindings", "/supply/suppliers", "/supply/carrier-mappings", "/supply/health"];
    const finance = filterMenu(MENU, new Set(["supply:read", "settlement:read"]));
    expect(paths(finance, "supply")).toEqual(supplyPages);
    const ops = filterMenu(MENU, new Set(["supply:read", "supply:manage", "supply:operate"]));
    expect(paths(ops, "supply")).toContain("/supply/manual-orders");
    // 客服（无供应链权限点）看不到整个分组，直接打开地址时按菜单权限拦（403 页）
    const cs = filterMenu(MENU, new Set(["cs:case", "aftersale:handle", "trade:order:read", "user:read"]));
    expect(tops(cs).map((m) => m.key)).not.toContain("supply");
    expect(requiredPermission("/supply/health")).toBe("supply:read");
    expect(requiredPermission("/supply/manual-orders")).toBe("supply:operate");
  });

  it("shows B2B 贸易 pages by b2b permissions: 知识库 for listing or kb, 站点发布 only with b2b:publish (B2B T7)", () => {
    const sales = filterMenu(MENU, new Set(["b2b:listing"]));
    expect(paths(sales, "b2b-site")).toEqual(["/b2b/listings", "/b2b/categories", "/b2b/kb"]);
    const kbOnly = filterMenu(MENU, new Set(["b2b:kb"]));
    expect(paths(kbOnly, "b2b-site")).toEqual(["/b2b/kb"]);
    const lead = filterMenu(MENU, new Set(["b2b:listing", "b2b:kb", "b2b:publish"]));
    expect(paths(lead, "b2b-site")).toEqual(["/b2b/listings", "/b2b/categories", "/b2b/kb", "/b2b/publish", "/b2b/publish/redirects"]);
    // 在线聊天（步 3 T12）：坐席与管理看在线接待，聊天设置只给管理；单独一个子菜单“在线接待”（#802）
    const agent = filterMenu(MENU, new Set(["b2b:listing", "chat:agent"]));
    expect(paths(agent, "b2b-chat")).toEqual(["/chat/desk"]);
    const chatLead = filterMenu(MENU, new Set(["b2b:publish", "chat:agent", "chat:manage"]));
    expect(paths(chatLead, "b2b-chat")).toEqual(["/chat/desk", "/chat/settings"]);
    expect(requiredPermission("/chat/desk")).toBe("chat:agent|chat:manage");
    expect(requiredPermission("/chat/settings")).toBe("chat:manage");
    const none = filterMenu(MENU, new Set(["cs:case"]));
    expect(none.map((m) => m.key)).not.toContain("grp-b2b");
    expect(requiredPermission("/b2b/publish")).toBe("b2b:publish");
    expect(requiredPermission("/b2b/listings")).toBe("b2b:listing");
    expect(requiredPermission("/b2b/kb")).toBe("b2b:listing|b2b:kb");
  });

  it("shows 商机与客户 first; 分派规则与报表 only for leads (B2B 步 2 T8)", () => {
    const b2b = (...p: string[]) => leaves(filterMenu(MENU, new Set(p)).filter((g) => g.key === "grp-b2b")).map((c) => c.path);
    expect(b2b("b2b:listing", "b2b:opportunity", "b2b:contact")).toEqual(["/b2b/opportunities", "/b2b/companies", "/b2b/listings", "/b2b/categories", "/b2b/kb"]);
    expect(b2b("b2b:opportunity-lead")).toEqual(["/b2b/opportunities", "/b2b/companies", "/b2b/assign-rules", "/b2b/reports"]);
    expect(b2b("b2b:listing", "b2b:kb", "b2b:publish", "b2b:opportunity", "b2b:opportunity-lead", "chat:manage")).toEqual([
      "/b2b/opportunities",
      "/b2b/companies",
      "/b2b/assign-rules",
      "/b2b/reports",
      "/chat/desk",
      "/chat/settings",
      "/b2b/listings",
      "/b2b/categories",
      "/b2b/kb",
      "/b2b/publish",
      "/b2b/publish/redirects",
    ]);
    expect(requiredPermission("/b2b/opportunities/OP-8K2F0001")).toBe("b2b:opportunity|b2b:opportunity-lead");
    expect(requiredPermission("/b2b/companies/901")).toBe("b2b:opportunity|b2b:opportunity-lead");
    expect(requiredPermission("/b2b/assign-rules")).toBe("b2b:opportunity-lead");
    expect(requiredPermission("/b2b/reports")).toBe("b2b:opportunity-lead");
  });

  it("hides parents whose children are all hidden", () => {
    const menu = filterMenu(MENU, new Set());
    expect(menu.map((m) => m.key)).toEqual(["grp-retail"]);
    expect(tops(menu).map((m) => m.key)).toEqual(["dashboard"]);
  });

  it("treats * as all permissions", () => {
    const menu = filterMenu(MENU, new Set(["*"]));
    expect(menu.map((m) => m.key)).toEqual(MENU.map((m) => m.key));
    expect(leaves(menu)).toHaveLength(leaves(MENU).length);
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


describe("withPassportPermissions（PASSPORT 模式，变更 5-#785、iteration-5 #803）", () => {
  it("员工账号与角色仍是站内页面，权限码换成 Passport 侧的", () => {
    const menu = withPassportPermissions(MENU);
    const accounts = sub(menu, "system")!.children!.find((c) => c.key === "accounts")!;
    const roles = sub(menu, "system")!.children!.find((c) => c.key === "roles")!;
    expect(accounts).toMatchObject({ path: "/system/accounts", permission: "passport:members:manage" });
    expect(roles).toMatchObject({ path: "/system/roles", permission: "passport:roles:manage" });
    expect(paths(filterMenu(menu, new Set(["passport:roles:manage"])), "system")).toEqual(["/system/roles"]);
    expect(sub(filterMenu(menu, new Set(["system:account"])), "system")).toBeUndefined();
    expect(requiredPermission("/system/accounts", menu)).toBe("passport:members:manage");
    expect(requiredPermission("/system/roles", menu)).toBe("passport:roles:manage");
    expect(requiredPermission("/system/audit", menu)).toBe("system:audit");
    expect(requiredPermission("/system/accounts")).toBe("system:account");
    // 原菜单不变（LOCAL 模式照旧）
    expect(sub(MENU, "system")!.children!.find((c) => c.key === "accounts")!.permission).toBe("system:account");
  });
});
