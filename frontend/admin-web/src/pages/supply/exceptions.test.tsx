import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ExceptionsPage } from "./ExceptionsPage";
import { FINANCE, OPS, session } from "./supply.test-utils";

const ticket = {
  id: "61",
  supplierId: "11",
  type: "CANCEL_INTERCEPT",
  refType: "PO",
  refId: "PO900",
  reasonCode: "NO_CANCEL_PORT",
  status: "OPEN",
  slaDueAt: "2026-01-01T00:00:00Z",
  version: 2,
};
const issue = { deliveryNo: "DL77", orderNo: "SO77", status: "PENDING_LABEL", issue: "HANDOFF_FAILED", handoffAttempts: 5 };

describe("异常工单", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("操作权限：人工拦截工单关闭时须给拦截结果；发货单待办可重新交接", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/exceptions/61/resolve", body: { ...ticket, status: "RESOLVED" } },
      { method: "POST", path: "/api/admin/v1/supply/delivery-issues/DL77/retry-handoff", body: { ...issue, issue: null } },
      { path: "/api/admin/v1/supply/delivery-issues", body: [issue] },
      { path: "/api/admin/v1/supply/exceptions", body: [ticket] },
    );
    renderPage(<ExceptionsPage />);
    expect(await screen.findByText("人工拦截（CANCEL_INTERCEPT）")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /处\s*理/ }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByLabelText("关闭"));
    fireEvent.click(await within(dialog).findByLabelText("拦截成功"));
    fireEvent.change(within(dialog).getByLabelText("处理说明"), { target: { value: "supplier confirmed" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/exceptions/61/resolve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/resolve"))!.body).toEqual({ version: 2, action: "CLOSE", note: "supplier confirmed", interceptSucceeded: true });

    fireEvent.click(screen.getByRole("tab", { name: "发货单待办" }));
    fireEvent.click(await screen.findByRole("button", { name: "重新交接" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/DL77/retry-handoff"))).toBe(true));
  });

  it("只读权限：没有认领、处理与待办操作", async () => {
    serve(session(FINANCE), { path: "/api/admin/v1/supply/delivery-issues", body: [issue] }, { path: "/api/admin/v1/supply/exceptions", body: [ticket] });
    renderPage(<ExceptionsPage />);
    expect(await screen.findByText("PO:PO900")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /认\s*领/ })).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "发货单待办" }));
    expect(await screen.findByText("DL77")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "重新交接" })).toBeNull();
    expect(screen.queryByRole("button", { name: "标记已处理" })).toBeNull();
  });
});
