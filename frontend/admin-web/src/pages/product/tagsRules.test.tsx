import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CsSettingsPage } from "../cs/CsSettingsPage";
import { InspectionCases } from "../listing/InspectionCases";
import { RulesPage } from "../listing/RulesPage";
import { calls, renderPage, serve } from "../../test-utils";
import { TagsPage, toDefineRequest } from "./TagsPage";

const session = (permissions: string[], staffId = "2") => ({
  path: "/api/admin/v1/session",
  body: { staffId, permissions },
});
const def = (over: object) => ({
  code: "plat.no_search",
  kind: "TAG",
  valueType: "BOOL",
  targets: ["OFFER"],
  writableBy: ["OPS"],
  propagate: [],
  capabilities: { SEARCHABLE: false },
  status: "ACTIVE",
  version: 3,
  createdBy: "1",
  ...over,
});

describe("标签与扩展属性", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("表单转请求：枚举逐行（展示名为空用值、空行忽略）、能力只声明拒绝", () => {
    const r = toDefineRequest({
      code: " plat.slip ",
      kind: "ATTRIBUTE",
      valueType: "ENUM",
      enumValues: [{ value: " STANDARD ", label: "标准" }, { value: "GIFT" }, { value: "" }],
      targets: ["OFFER"],
      writableBy: ["BUYER"],
      capabilities: ["SHOW_PRICE"],
    });
    expect(r.code).toBe("plat.slip");
    expect(r.enumValues).toEqual([
      { value: "STANDARD", label: "标准" },
      { value: "GIFT", label: "GIFT" },
    ]);
    expect(r.capabilities).toEqual({ SHOW_PRICE: false });
    expect(toDefineRequest({ code: "plat.x", kind: "TAG", valueType: "BOOL", targets: [], writableBy: [] }).enumValues).toEqual([]);
  });

  it("提交人不能复核自己的能力变更，另一人可以", async () => {
    serve(session(["ext:definition"], "2"), {
      path: "/api/admin/v1/tags/definitions",
      body: [def({ pendingCapabilities: { CARTABLE: false }, pendingBy: "2" })],
    });
    renderPage(<TagsPage />);
    expect(await screen.findByText("plat.no_search")).toBeTruthy();
    const approve = await screen.findByRole("button", { name: "复核通过" });
    await waitFor(() => expect((approve as HTMLButtonElement).disabled).toBe(true));
    cleanup();

    serve(
      session(["ext:definition"], "9"),
      {
        method: "POST",
        path: "/api/admin/v1/tags/definitions/plat.no_search/capabilities/approve",
        body: def({}),
      },
      { path: "/api/admin/v1/tags/definitions", body: [def({ pendingCapabilities: { CARTABLE: false }, pendingBy: "2" })] },
    );
    renderPage(<TagsPage />);
    const ok = await screen.findByRole("button", { name: "复核通过" });
    await waitFor(() => expect((ok as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(ok);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/capabilities/approve"))?.body).toEqual({
        expectedVersion: 3,
      }),
    );
  });

  it("只有打标权限时看不到规则页，也不能改定义", async () => {
    serve(session(["ext:tag"]), { path: "/api/admin/v1/tags/definitions", body: [def({})] });
    renderPage(<TagsPage />);
    expect(await screen.findByRole("tab", { name: "打标" })).toBeTruthy();
    expect(screen.queryByRole("tab", { name: "规则打标" })).toBeNull();
    expect(screen.queryByRole("button", { name: "新建定义" })).toBeNull();
  });

  it("按实体查询标签并撤标", async () => {
    serve(
      session(["ext:tag"]),
      { path: "/api/admin/v1/tags/definitions", body: [def({})] },
      {
        method: "DELETE",
        path: "/api/admin/v1/tags/entities/OFFER/77/plat.no_search",
        body: [],
      },
      {
        path: "/api/admin/v1/tags/entities/OFFER/77",
        body: [
          { entityType: "OFFER", entityId: "77", code: "plat.no_search", value: "", source: "OPS", status: "ACTIVE" },
          { entityType: "OFFER", entityId: "77", code: "plat.final_sale", value: "", source: "RULE", status: "REVOKED" },
        ],
      },
    );
    renderPage(<TagsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "打标" }));
    fireEvent.change(await screen.findByLabelText("实体 ID"), { target: { value: "77" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    // 来源与状态走字典（变更 iteration-5 #758）
    expect(await screen.findByText("规则打标")).toBeTruthy();
    expect(screen.getByText("生效中")).toBeTruthy();
    expect(screen.getByText("已撤标")).toBeTruthy();
    expect(screen.queryByText("RULE")).toBeNull();
    fireEvent.click(await screen.findByRole("button", { name: /撤\s*标/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE")).toBe(true));
  });
});

describe("合规规则库", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const set = (over: object) => ({
    id: "5",
    ruleVersion: 2,
    status: "PENDING_REVIEW",
    content: { rules: [{ code: "a" }], categoryWarnings: [], shipDefaults: [] },
    version: 1,
    submittedBy: "2",
    ...over,
  });

  it("提交人不能复核发布", async () => {
    serve(session(["listing:rules"], "2"), { path: "/api/admin/v1/listing/rule-sets", body: [set({})] });
    renderPage(<RulesPage />);
    const btn = await screen.findByRole("button", { name: "复核发布" });
    await waitFor(() => expect((btn as HTMLButtonElement).disabled).toBe(true));
  });

  it("另一人复核发布带版本号", async () => {
    serve(
      session(["listing:rules"], "9"),
      { method: "POST", path: "/api/admin/v1/listing/rule-sets/5/approve", body: set({ status: "PUBLISHED" }) },
      { path: "/api/admin/v1/listing/rule-sets", body: [set({})] },
    );
    renderPage(<RulesPage />);
    const btn = await screen.findByRole("button", { name: "复核发布" });
    await waitFor(() => expect((btn as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(btn);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/5/approve"))?.body).toMatchObject({ expectedVersion: 1 }),
    );
  });
});

describe("巡检案件", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const caseRow = {
    id: "8",
    offerId: "77",
    title: "The best cable",
    ruleVersion: 1,
    hits: [{ ruleCode: "builtin.prohibited", kind: "PROHIBITED", field: "Title", matched: "best" }],
    status: "OPEN",
    version: 4,
  };

  it("下架要写原因", async () => {
    serve(
      session(["listing:inspection"]),
      { method: "POST", path: "/api/admin/v1/listing/inspection-cases/8/delist", status: 204 },
      { path: "/api/admin/v1/listing/inspection-cases", body: { items: [caseRow], total: 1 } },
    );
    renderPage(<InspectionCases />);
    fireEvent.click(await screen.findByRole("button", { name: /下\s*架/ }));
    fireEvent.change(await screen.findByLabelText("处理原因"), { target: { value: "违禁词" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/8/delist"))?.body).toEqual({ expectedVersion: 4, note: "违禁词" }),
    );
  });

  it("只读权限没有处理按钮", async () => {
    serve(session(["product:review"]), {
      path: "/api/admin/v1/listing/inspection-cases",
      body: { items: [caseRow], total: 1 },
    });
    renderPage(<InspectionCases />);
    expect(await screen.findByText("The best cable")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /下\s*架/ })).toBeNull();
    expect(screen.queryByRole("button", { name: "立即巡检" })).toBeNull();
  });
});

describe("队列与时限", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("保存分派方式与成员", async () => {
    calls.length = 0;
    serve(
      {
        path: "/api/admin/v1/cs/settings/queues/GENERAL/members",
        body: [{ staffId: "3", name: "Ann", openCases: 1 }],
      },
      { method: "PUT", path: "/api/admin/v1/cs/settings/queues/GENERAL/members", body: [] },
      { method: "PUT", path: "/api/admin/v1/cs/settings/queues/GENERAL", status: 204 },
      {
        path: "/api/admin/v1/cs/settings",
        body: {
          queues: [{ code: "GENERAL", name: "咨询", caseTypes: ["INQUIRY"], assignMode: "MANUAL", businessHours: {}, enabled: true }],
          policies: [
            {
              queueCode: "GENERAL",
              priority: "P3",
              channel: "*",
              firstResponseMinutes: 1440,
              resolveMinutes: 4320,
              businessHoursOnly: false,
              escalation: [{ level: 1, notifyRole: "CS_LEAD" }],
            },
          ],
          staff: [{ staffId: "3", name: "Ann" }],
        },
      },
    );
    renderPage(<CsSettingsPage />);
    expect(await screen.findByText("L1 客服主管")).toBeTruthy();
    expect(screen.getByText("全部渠道")).toBeTruthy(); // 渠道列走字典，* 为全部渠道（变更 iteration-5 #758）
    fireEvent.click(await screen.findByRole("button", { name: /设\s*置/ }));
    fireEvent.click(await screen.findByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/members"))?.body).toEqual({ staffIds: ["3"] }),
    );
    expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/GENERAL"))?.body).toMatchObject({
      assignMode: "MANUAL",
      enabled: true,
    });
  });
});
