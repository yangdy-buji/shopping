import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CsSettingsPage } from "../cs/CsSettingsPage";
import { InspectionCases } from "../listing/InspectionCases";
import { RulesPage } from "../listing/RulesPage";
import { calls, renderPage, serve } from "../../test-utils";
import { TagsPage } from "./TagsPage";

const session = (permissions: string[], staffId = "2") => ({
  path: "/api/admin/v1/session",
  body: { staffId, permissions },
});
const def = (over: object) => ({
  code: "plat.oversize",
  kind: "TAG",
  valueType: "BOOL",
  targets: ["PRODUCT", "OFFER"],
  writableBy: ["OPS"],
  propagate: [],
  capabilities: {},
  status: "ACTIVE",
  version: 2,
  createdBy: "1",
  ...over,
});
const lastDialog = () => {
  const all = screen.getAllByRole("dialog");
  return all[all.length - 1];
};

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("标签定义操作", () => {
  it("启用、废弃、退役与改能力各发对应请求", async () => {
    serve(
      session(["ext:definition", "ext:tag"], "9"),
      { method: "POST", path: "/api/admin/v1/tags/definitions", body: def({}) },
      {
        path: "/api/admin/v1/tags/definitions",
        body: [
          def({ code: "plat.a", status: "DRAFT" }),
          def({ code: "plat.b" }),
          def({ code: "plat.c", status: "DEPRECATED" }),
          def({ code: "plat.d", pendingCapabilities: { CARTABLE: false }, pendingBy: "1" }),
        ],
      },
    );
    renderPage(<TagsPage />);
    fireEvent.click(await screen.findByRole("button", { name: /启\s*用/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/plat.a/activate"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /退\s*役/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/plat.c/retire"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /驳\s*回/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/plat.d/capabilities/reject"))).toBe(true));
    fireEvent.click(screen.getAllByRole("button", { name: /废\s*弃/ })[0]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/deprecate"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "改能力" }));
    const dialog = await waitFor(lastDialog);
    fireEvent.click(within(dialog).getByRole("button", { name: "提交复核" }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/plat.b/capabilities"))?.body).toEqual({
        capabilities: {},
        expectedVersion: 2,
      }),
    );
  });

  it("新建定义走表单", async () => {
    serve(
      session(["ext:definition"]),
      { method: "POST", path: "/api/admin/v1/tags/definitions", body: def({}) },
      { path: "/api/admin/v1/tags/definitions", body: [] },
    );
    renderPage(<TagsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "新建定义" }));
    const dialog = await waitFor(lastDialog);
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: "plat.new_tag" } });
    fireEvent.mouseDown(within(dialog).getByLabelText("适用实体"));
    fireEvent.click(await screen.findByText("ORDER_ITEM"));
    fireEvent.click(within(dialog).getByRole("button", { name: "保存草稿" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({
        code: "plat.new_tag",
        targets: ["ORDER_ITEM"],
      }),
    );
  });
});

describe("打标与规则", () => {
  it("批量打标与可选属性", async () => {
    serve(
      session(["ext:tag"]),
      { method: "POST", path: "/api/admin/v1/tags/batch", body: { succeeded: 1, failed: 1 } },
      { method: "PUT", path: "/api/admin/v1/tags/offers/77/attr-options", status: 204 },
      {
        path: "/api/admin/v1/tags/definitions",
        body: [def({}), def({ code: "plat.packing_slip", targets: ["OFFER", "CART_ITEM"] })],
      },
    );
    renderPage(<TagsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "打标" }));
    fireEvent.change(await screen.findByLabelText("批量 ID"), { target: { value: "1, 2" } });
    fireEvent.mouseDown(screen.getByLabelText("批量标签"));
    fireEvent.click((await screen.findAllByText("plat.oversize")).pop()!);
    fireEvent.click(screen.getByRole("button", { name: "批量打标" }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/batch"))?.body).toMatchObject({
        entityIds: ["1", "2"],
        code: "plat.oversize",
      }),
    );

    fireEvent.change(screen.getByLabelText("可选属性 offer"), { target: { value: "77" } });
    fireEvent.change(screen.getByLabelText("可选值列表"), { target: { value: "STANDARD,GIFT" } });
    fireEvent.mouseDown(screen.getByLabelText("可选属性"));
    fireEvent.click((await screen.findAllByText("plat.packing_slip")).pop()!);
    fireEvent.click(screen.getAllByRole("button", { name: /保\s*存/ }).pop()!);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/attr-options"))?.body).toEqual({
        options: [{ code: "plat.packing_slip", values: ["STANDARD", "GIFT"], required: false }],
      }),
    );
  });

  it("规则：停用、立即执行", async () => {
    serve(
      session(["ext:definition"]),
      { method: "POST", path: "/api/admin/v1/tags/rules/apply", body: { changed: 3 } },
      { method: "POST", path: "/api/admin/v1/tags/rules", body: [] },
      {
        path: "/api/admin/v1/tags/rules",
        body: [
          {
            ruleId: "4",
            code: "plat.oversize",
            value: "",
            condition: { categoryIds: ["1"], brandIds: [], compliance: [] },
            enabled: true,
            version: 1,
          },
        ],
      },
      { path: "/api/admin/v1/tags/definitions", body: [def({})] },
    );
    renderPage(<TagsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "规则打标" }));
    fireEvent.click(await screen.findByRole("button", { name: /停\s*用/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/rules"))?.body).toMatchObject({
        ruleId: "4",
        enabled: false,
        expectedVersion: 1,
      }),
    );
    fireEvent.click(screen.getByRole("button", { name: "立即执行" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/rules/apply"))).toBe(true));
  });
});

describe("规则库草稿", () => {
  const draft = {
    id: "5",
    ruleVersion: 3,
    status: "DRAFT",
    content: { rules: [] },
    version: 1,
    createdBy: "2",
  };

  it("新建、提交、编辑（非法 JSON 不发请求）", async () => {
    serve(
      session(["listing:rules"], "2"),
      { method: "POST", path: "/api/admin/v1/listing/rule-sets/5/submit", body: draft },
      { method: "PUT", path: "/api/admin/v1/listing/rule-sets/5", body: draft },
      { method: "POST", path: "/api/admin/v1/listing/rule-sets", body: draft },
      { path: "/api/admin/v1/listing/rule-sets", body: [draft] },
    );
    renderPage(<RulesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "从当前版本新建草稿" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "提交复核" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/5/submit"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const dialog = await waitFor(lastDialog);
    fireEvent.change(within(dialog).getByLabelText("规则内容"), { target: { value: "{" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await new Promise((r) => setTimeout(r, 50));
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.change(within(dialog).getByLabelText("规则内容"), { target: { value: '{"rules":[]}' } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ content: { rules: [] }, expectedVersion: 1 }),
    );
  });

  it("编辑过内容的人不能复核，驳回可以", async () => {
    serve(
      session(["listing:rules"], "2"),
      { method: "POST", path: "/api/admin/v1/listing/rule-sets/5/reject", body: draft },
      { path: "/api/admin/v1/listing/rule-sets", body: [{ ...draft, status: "PENDING_REVIEW", submittedBy: "9" }] },
    );
    renderPage(<RulesPage />);
    const approve = await screen.findByRole("button", { name: "复核发布" });
    await waitFor(() => expect((approve as HTMLButtonElement).disabled).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /驳\s*回/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/5/reject"))).toBe(true));
  });
});

describe("巡检与时限操作", () => {
  it("立即巡检与切换状态", async () => {
    serve(
      session(["listing:inspection"]),
      { method: "POST", path: "/api/admin/v1/listing/inspection-cases/scan", body: { opened: 2 } },
      { path: "/api/admin/v1/listing/inspection-cases", body: { items: [], total: 0 } },
    );
    renderPage(<InspectionCases />);
    await waitFor(() => expect(screen.getByRole("button", { name: "立即巡检" })).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "立即巡检" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/scan"))).toBe(true));
    expect(calls.find((c) => c.path.includes("status=OPEN"))).toBeTruthy();
  });

  it("修改时限策略", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/settings/policies", status: 204 },
      {
        path: "/api/admin/v1/cs/settings",
        body: {
          queues: [],
          staff: [],
          policies: [
            {
              queueCode: "GENERAL",
              priority: "P3",
              channel: "CHAT",
              firstResponseMinutes: 10,
              resolveMinutes: 4320,
              businessHoursOnly: true,
              escalation: [{ level: 1, notifyRole: "CS_LEAD" }],
            },
          ],
        },
      },
    );
    renderPage(<CsSettingsPage />);
    // 队列与处理时限分两个页签（变更 5-#798），先切到“处理时限”
    fireEvent.click(await screen.findByRole("tab", { name: "处理时限" }));
    fireEvent.click(await screen.findByRole("button", { name: /修\s*改/ }));
    const dialog = await waitFor(lastDialog);
    fireEvent.change(within(dialog).getByLabelText("首次响应分钟"), { target: { value: "15" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/policies"))?.body).toMatchObject({
        firstResponseMinutes: 15,
        resolveMinutes: 4320,
        businessHoursOnly: true,
      }),
    );
  });
});
