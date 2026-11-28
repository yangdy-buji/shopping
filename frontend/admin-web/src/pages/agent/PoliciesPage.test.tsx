import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { PoliciesPage } from "./PoliciesPage";

const actions = [
  {
    code: "product.title.update",
    name: "改商品标题",
    rollbackable: true,
    externalVisible: true,
    risks: ["buyerVisible"],
    limitKeys: { perDay: "COUNT_PER_DAY", perProductPerWeek: "COUNT_PER_TARGET_PER_WEEK" },
  },
];

const tree = [
  { bizCode: "2c", name: "面向消费者", status: "ACTIVE", effectiveLevel: "L0", effectiveLimits: {}, effectiveShadow: false },
  { bizCode: "vsmall.2c", name: "站点", parentCode: "2c", status: "ACTIVE", effectiveLevel: "L0", effectiveLimits: {}, effectiveShadow: false },
  {
    bizCode: "self.vsmall.2c",
    name: "自营",
    parentCode: "vsmall.2c",
    status: "ACTIVE",
    own: { level: "L2", limits: { perDay: 2 }, shadow: false, changedBy: 1, changedAt: "2026-11-18T00:00:00Z", version: 3 },
    effectiveLevel: "L2",
    effectiveLimits: { perDay: 2 },
    effectiveShadow: false,
    source: "self.vsmall.2c",
  },
  {
    bizCode: "dropship.self.vsmall.2c",
    name: "直发",
    parentCode: "self.vsmall.2c",
    status: "ACTIVE",
    effectiveLevel: "L2",
    effectiveLimits: { perDay: 2 },
    effectiveShadow: false,
    source: "self.vsmall.2c",
  },
];

const row = (code: string) => screen.getAllByRole("row").find((r) => within(r).queryByText(code))!;

const routes = (...extra: Parameters<typeof serve>) =>
  serve(
    ...extra,
    { path: "/api/admin/v1/agent/policies/actions", body: actions },
    { path: "/api/admin/v1/agent/policies/switches", body: { gatewayOn: true, suggestOnly: false, suggestOnlyVersion: 4 } },
    { path: "/api/admin/v1/agent/policies?actionCode=", body: tree },
  );

describe("自动化级别", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("按业务身份树显示生效级别与继承来源", async () => {
    routes();
    renderPage(<PoliciesPage />);
    expect(await screen.findByText("dropship.self.vsmall.2c")).toBeTruthy();
    expect(within(row("dropship.self.vsmall.2c")).getByText("继承自 self.vsmall.2c")).toBeTruthy();
    expect(within(row("dropship.self.vsmall.2c")).getByText("L2")).toBeTruthy();
    expect(within(row("dropship.self.vsmall.2c")).getByText("每日次数 2 次")).toBeTruthy();
    expect(within(row("self.vsmall.2c")).getByText("本身配置")).toBeTruthy();
    expect(within(row("vsmall.2c")).getByText("未配置（L0）")).toBeTruthy();
    expect(within(row("self.vsmall.2c")).getByRole("button", { name: /删\s*除/ })).toBeTruthy();
    expect(within(row("dropship.self.vsmall.2c")).queryByRole("button", { name: /删\s*除/ })).toBeNull();
    expect(screen.getByText("风险：买家看得到")).toBeTruthy();
    expect(screen.getByText("已开启")).toBeTruthy();
  });

  it("修改本身配置带版本与限额", async () => {
    routes({ method: "PUT", path: "/api/admin/v1/agent/policies", body: {} });
    renderPage(<PoliciesPage />);
    await screen.findByText("dropship.self.vsmall.2c");
    fireEvent.click(within(row("self.vsmall.2c")).getByRole("button", { name: /修\s*改/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/建议起始级别不超过 L1/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("同一对象每周次数"), { target: { value: "1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({
      actionCode: "product.title.update",
      bizCode: "self.vsmall.2c",
      level: "L2",
      limits: { perDay: 2, perProductPerWeek: 1 },
      shadow: false,
      version: 3,
    });
  });

  it("删除本身配置改为继承", async () => {
    routes({ method: "POST", path: "/api/admin/v1/agent/policies/remove", body: {} });
    renderPage(<PoliciesPage />);
    await screen.findByText("dropship.self.vsmall.2c");
    fireEvent.click(within(row("self.vsmall.2c")).getByRole("button", { name: /删\s*除/ }));
    fireEvent.click(await screen.findByRole("button", { name: /^OK$|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/remove"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/remove"))!.body).toMatchObject({ bizCode: "self.vsmall.2c", version: 3 });
  });

  it("总开关须二次确认后才切换", async () => {
    routes({ method: "POST", path: "/api/admin/v1/agent/policies/suggest-only", body: { gatewayOn: true, suggestOnly: true, suggestOnlyVersion: 5 } });
    renderPage(<PoliciesPage />);
    await screen.findByText("已开启");
    fireEvent.click(screen.getByRole("switch", { name: "全部只建议（总开关）" }));
    expect((await screen.findAllByText("把所有 AI 动作降为只建议？")).length).toBeGreaterThan(0);
    expect(calls.some((c) => c.path.endsWith("/suggest-only"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/suggest-only"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/suggest-only"))!.body).toEqual({ enabled: true, version: 4, confirm: true });
  });

  it("手动提交一个动作走同一个网关", async () => {
    routes({ method: "POST", path: "/api/admin/v1/agent/policies/submit", body: { runId: 1, status: "PENDING", level: "L1", policyLevel: "L1", levelSource: "self.vsmall.2c", flags: [], errors: [], duplicate: false } });
    renderPage(<PoliciesPage />);
    await screen.findByText("dropship.self.vsmall.2c");
    // 手动提交区默认收起（只有技术人员验证配置时用），先展开
    fireEvent.click(screen.getByText("手动提交一个动作（验证配置）"));
    fireEvent.change(screen.getByLabelText("动作内容（JSON）"), { target: { value: '{"productId":7,"newTitle":"X"}' } });
    fireEvent.click(screen.getByRole("button", { name: /^提\s*交$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/submit"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/submit"))!.body).toMatchObject({
      actionCode: "product.title.update",
      bizCode: "self.vsmall.2c",
      inputJson: '{"productId":7,"newTitle":"X"}',
    });
    expect(await screen.findByText("已提交：PENDING（L1）")).toBeTruthy();
  });

  it("动作内容 JSON 实时校验，格式不对不提交", async () => {
    routes({ method: "POST", path: "/api/admin/v1/agent/policies/submit", body: { runId: 1, status: "PENDING", level: "L1" } });
    renderPage(<PoliciesPage />);
    await screen.findByText("dropship.self.vsmall.2c");
    fireEvent.change(screen.getByLabelText("动作内容（JSON）"), { target: { value: '{"productId":' } });
    expect(await screen.findByText("JSON 格式不正确，请检查括号、引号与逗号")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /提\s*交/ }));
    await new Promise((r) => setTimeout(r, 50));
    expect(calls.some((c) => c.path.endsWith("/submit"))).toBe(false);
  });
});
