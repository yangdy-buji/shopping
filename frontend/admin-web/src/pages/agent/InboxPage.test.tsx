import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { InboxPage, joinFields, splitTopLevel } from "./InboxPage";

const base = {
  actionCode: "product.title.update",
  actionName: "改商品标题",
  bizCode: "self.vsmall.2c",
  policyLevel: "L1",
  levelSource: "self.vsmall.2c",
  source: "ROLE:product-editor",
  inputJson: '{"productId":7,"newTitle":"New"}',
  createdAt: "2026-11-18T10:00:00Z",
  version: 0,
};

const items = [
  { ...base, id: 11, runId: 101, type: "PREPARED", status: "PENDING", runStatus: "PENDING", level: "L1", flags: [], target: "product:7", summary: "buyers search braided", impact: '"Old" → "New"', rollbackable: false },
  { ...base, id: 12, runId: 102, type: "PREPARED", status: "PENDING", runStatus: "PENDING", level: "L1", policyLevel: "L2", flags: ["OVER_LIMIT"], target: "product:8", impact: '"A" → "B"', rollbackable: false },
  { ...base, id: 13, runId: 103, type: "SUGGESTION", status: "PENDING", runStatus: "SUGGESTED", level: "L0", flags: ["KILL_SWITCH"], target: "product:9", impact: '"C" → "D"', rollbackable: false },
  { ...base, id: 14, runId: 104, type: "EXECUTED", status: "NOTICE", runStatus: "EXECUTED", level: "L2", policyLevel: "L2", flags: [], target: "product:10", impact: '"E" → "F"', rollbackable: true },
];

const row = (text: string) => screen.getAllByRole("row").find((r) => within(r).queryByText(text))!;

describe("待我处理", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出动作、预期影响、依据、级别来源与降级标记；只建议的条目没有批准按钮", async () => {
    serve({ path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } });
    renderPage(<InboxPage />);
    expect(await screen.findByText('"Old" → "New"')).toBeTruthy();
    expect(screen.getByText("buyers search braided")).toBeTruthy();
    expect(screen.getAllByText("来自 self.vsmall.2c").length).toBeGreaterThan(0);
    expect(within(row('"A" → "B"')).getByText("超限额")).toBeTruthy();
    expect(within(row('"A" → "B"')).getByText("策略 L2")).toBeTruthy();
    const suggestion = row('"C" → "D"');
    expect(within(suggestion).getByText("总开关：只建议")).toBeTruthy();
    expect(within(suggestion).queryByRole("button", { name: /^批\s*准$/ })).toBeNull();
    expect(within(suggestion).getByRole("button", { name: /忽\s*略/ })).toBeTruthy();
  });

  it("客服（无 agent:inbox-all）只见客服类说明，不显示巡检页签（变更 5-#795）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "4", permissions: ["agent:inbox", "cs:case"] } },
      { path: "/api/admin/v1/agent/inbox", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    expect(await screen.findByText("你只看得到客服类条目（工单分类、工单回复、评价回复）；其他类别由自营运营处理。")).toBeTruthy();
    expect(screen.queryByRole("tab", { name: "巡检发现" })).toBeNull();
    expect(screen.getByRole("tab", { name: "待处理" })).toBeTruthy();
  });

  it("自营运营（agent:inbox-all）看全部页签", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["agent:inbox", "agent:inbox-all"] } },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"Old" → "New"');
    expect(screen.getByRole("tab", { name: "巡检发现" })).toBeTruthy();
    expect(screen.queryByText("你只看得到客服类条目（工单分类、工单回复、评价回复）；其他类别由自营运营处理。")).toBeNull();
  });

  it("勾选后批量批准，显示成功与失败条数", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/agent/inbox/batch-approve", body: [{ itemId: 11, ok: true }, { itemId: 12, ok: false, errorCode: "AGT_INBOX_ALREADY_DECIDED" }] },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"Old" → "New"');
    fireEvent.click(within(row('"Old" → "New"')).getByRole("checkbox"));
    fireEvent.click(within(row('"A" → "B"')).getByRole("checkbox"));
    // 只建议与已自动执行的条目不能勾选
    expect((within(row('"C" → "D"')).getByRole("checkbox") as HTMLInputElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: /批量批准（2）/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/batch-approve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/batch-approve"))!.body).toEqual({ itemIds: [11, 12] });
    expect(await screen.findByText("已批准 1 条，1 条失败")).toBeTruthy();
  });

  it("已生效的动作可以撤销（二次确认后按动作记录撤销）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/agent/inbox/runs/104/rollback", body: { ...items[3], runStatus: "ROLLED_BACK", rollbackable: false } },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"E" → "F"');
    expect(within(row('"Old" → "New"')).queryByRole("button", { name: /撤\s*销/ })).toBeNull();
    fireEvent.click(within(row('"E" → "F"')).getByRole("button", { name: /撤\s*销/ }));
    fireEvent.click(await screen.findByRole("button", { name: /^OK$|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/runs/104/rollback"))).toBe(true));
    expect(await screen.findByText("已撤销")).toBeTruthy();
  });

  it("批准、修改后批准与驳回（选原因）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/agent/inbox/11/approve-with-edit", body: { ...items[0], status: "APPROVED" } },
      { method: "POST", path: "/api/admin/v1/agent/inbox/11/approve", body: { ...items[0], status: "APPROVED" } },
      { method: "POST", path: "/api/admin/v1/agent/inbox/12/reject", body: { ...items[1], status: "REJECTED" } },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"Old" → "New"');
    fireEvent.click(within(row('"Old" → "New"')).getByRole("button", { name: /^批\s*准$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/11/approve"))).toBe(true));

    fireEvent.click(within(row('"Old" → "New"')).getByRole("button", { name: /修改后批准/ }));
    const edit = await lastDialog();
    // 动作内容按字段生成表单，不再手写 JSON（变更 iteration-5 #797）
    expect((within(edit).getByLabelText("productId") as HTMLInputElement).value).toBe("7");
    const box = within(edit).getByLabelText("newTitle");
    expect((box as HTMLTextAreaElement).value).toBe("New");
    fireEvent.change(box, { target: { value: "Edited" } });
    fireEvent.click(within(edit).getByRole("button", { name: /批\s*准/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/approve-with-edit"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/approve-with-edit"))!.body).toEqual({ inputJson: '{"productId":7,"newTitle":"Edited"}' });

    fireEvent.click(within(row('"A" → "B"')).getByRole("button", { name: /驳\s*回/ }));
    const dialog = await lastDialog();
    await pick("原因", "不符合政策", dialog);
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/12/reject"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/12/reject"))!.body).toMatchObject({ reason: "POLICY" });
  });

  it("切到「已自动执行」按类型查询", async () => {
    serve({ path: "/api/admin/v1/agent/inbox", body: { items: [items[3]], total: 1, page: 1, size: 20 } });
    renderPage(<InboxPage />);
    await screen.findByText('"E" → "F"');
    fireEvent.click(screen.getByRole("tab", { name: "已自动执行" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("type=EXECUTED"))).toBe(true));
  });

  it("按动作与角色筛选（来源 ROLE:<角色>）", async () => {
    serve(
      { path: "/api/admin/v1/agent/inbox/actions", body: [{ code: "cs.reply.general", name: "回复其他工单" }, { code: "product.title.update", name: "改商品标题" }] },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"Old" → "New"');
    await pick("按动作筛选", "回复其他工单（cs.reply.general）");
    await waitFor(() => expect(calls.some((c) => c.path.includes("actionCode=cs.reply.general"))).toBe(true));
    await pick("按角色筛选", "客服");
    await waitFor(() => expect(calls.some((c) => c.path.includes("actionCode=cs.reply.general") && c.path.includes("source=cs"))).toBe(true));
  });

  it("全选本页可批准后批量批准，失败的逐条列出原因", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/agent/inbox/batch-approve",
        body: [
          { itemId: 11, ok: true, errors: [] },
          { itemId: 12, ok: false, errorCode: "AGT_ACTION_INVALID_INPUT", errors: ["case.closed"] },
        ],
      },
      { path: "/api/admin/v1/agent/inbox", body: { items, total: 4, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    await screen.findByText('"Old" → "New"');
    fireEvent.click(screen.getByRole("button", { name: /全选本页可批准/ }));
    fireEvent.click(screen.getByRole("button", { name: /批量批准（2）/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/batch-approve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/batch-approve"))!.body).toEqual({ itemIds: [11, 12] });
    expect(await screen.findByText("以下条目未批准，仍在待处理")).toBeTruthy();
    expect(screen.getByText("条目 12：AGT_ACTION_INVALID_INPUT（case.closed）")).toBeTruthy();
  });

  it("巡检发现：按动作 patrol.finding 查询，规则开关，带建议动作的可转为动作", async () => {
    const finding = {
      ...base,
      id: 21,
      runId: 201,
      actionCode: "patrol.finding",
      actionName: "巡检发现",
      type: "SUGGESTION",
      status: "PENDING",
      runStatus: "SUGGESTED",
      level: "L0",
      policyLevel: "L0",
      flags: [],
      target: "offer:7",
      impact: "Margin below the floor",
      rollbackable: false,
      inputJson: '{"rule":"LOW_MARGIN","suggestedAction":"pricing.follow-cost","suggestedInput":{"offerId":7}}',
    };
    serve(
      { method: "POST", path: "/api/admin/v1/agent/patrol/findings/21/convert", body: { runId: 301, status: "PENDING", inboxItemId: 31 } },
      { method: "PUT", path: "/api/admin/v1/agent/patrol/rules/SHIP_OVERDUE", body: { code: "SHIP_OVERDUE", name: "超时未发货的订单", family: "OVERDUE", enabled: false } },
      { path: "/api/admin/v1/agent/patrol/rules", body: [{ code: "SHIP_OVERDUE", name: "超时未发货的订单", family: "OVERDUE", enabled: true }] },
      { path: "/api/admin/v1/agent/inbox", body: { items: [finding], total: 1, page: 1, size: 20 } },
    );
    renderPage(<InboxPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "巡检发现" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("actionCode=patrol.finding"))).toBe(true));
    fireEvent.click(await screen.findByRole("switch", { name: "超时未发货的订单" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/rules/SHIP_OVERDUE"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ enabled: false });
    fireEvent.click(within(row("Margin below the floor")).getByRole("button", { name: /转为动作/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/findings/21/convert"))).toBe(true));
  });
});

describe("修改后批准的字段拆分", () => {
  it("未改动的字段按原文写回，19 位 ID 不丢精度", () => {
    const raw = '{"offerId":2126548199751180289,"title":"A \\"q\\"","flag":true,"meta":{"ids":[2126548199751180290]},"x":null}';
    const fields = splitTopLevel(raw)!;
    expect(fields.map((f) => f.kind)).toEqual(["number", "string", "boolean", "complex", "null"]);
    const out = joinFields(fields, { offerId: "2126548199751180289", title: 'A "q"', flag: false, x: "" });
    expect(out).toBe('{"offerId":2126548199751180289,"title":"A \\"q\\"","flag":false,"meta":{"ids":[2126548199751180290]},"x":null}');
    expect(splitTopLevel("[1]")).toBeUndefined();
    expect(splitTopLevel("{")).toBeUndefined();
  });
});
