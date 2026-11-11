import { describe, expect, it } from "vitest";
import { MENU, filterMenu } from "./menu";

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

  it("hides parents whose children are all hidden", () => {
    const menu = filterMenu(MENU, new Set());
    expect(menu.map((m) => m.key)).toEqual(["dashboard"]);
  });

  it("treats * as all permissions", () => {
    const menu = filterMenu(MENU, new Set(["*"]));
    expect(menu.map((m) => m.key)).toEqual(MENU.map((m) => m.key));
  });
});
