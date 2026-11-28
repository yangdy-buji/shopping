import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ClaimsPage } from "./ClaimsPage";
import { FINANCE, OPS, session } from "./supply.test-utils";

const draft = {
  claimNo: "AS900",
  aftersaleNo: "AS900",
  supplierId: "12",
  supplierName: "CJ",
  providerCode: "cj",
  poNo: "PO900",
  orderNo: "SO900",
  type: "REFUND",
  reasonCode: "DAMAGED_IN_SHIPPING",
  status: "DRAFT",
  maxAmount: { amount: "30.00", currency: "USD" },
  offline: false,
  supportsClaims: true,
  lines: [{ itemId: "1", lineNo: "1", quantity: 1 }],
  deadlineAt: "2099-01-01T00:00:00Z",
  version: 0,
};
const manual = { ...draft, claimNo: "AS901", supplierName: "Acme Manual", providerCode: "manual", supportsClaims: false };

describe("供应商索赔", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("草稿提交给供应商：金额两位小数、证据按行拆分；没有索赔端口的供应商改为登记线下结果（平台 SPI S9）", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/claims/AS900/submit", body: { ...draft, status: "SUBMITTED" } },
      { method: "POST", path: "/api/admin/v1/supply/claims/AS901/offline-result", body: { ...manual, status: "APPROVED" } },
      { path: "/api/admin/v1/supply/claims", body: [draft, manual] },
    );
    renderPage(<ClaimsPage />);
    expect(await screen.findByText("AS900")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "提交索赔" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("请求金额（美元）"), { target: { value: "12.3" } });
    fireEvent.change(within(dialog).getByLabelText("说明（不要写买家个人信息）"), { target: { value: "broken on arrival" } });
    fireEvent.change(within(dialog).getByLabelText("证据链接（https，每行一个）"), { target: { value: "https://img.example/a.jpg\nhttps://img.example/b.jpg" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/AS900/submit"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/submit"))!.body).toEqual({
      type: "REFUND",
      amount: "12.30",
      description: "broken on arrival",
      evidenceUrls: ["https://img.example/a.jpg", "https://img.example/b.jpg"],
    });

    fireEvent.click(screen.getByRole("button", { name: "登记线下结果" }));
    const offline = await lastDialog();
    fireEvent.change(within(offline).getByLabelText("赔付金额（美元）"), { target: { value: "8" } });
    fireEvent.change(within(offline).getByLabelText("说明"), { target: { value: "supplier credited by email" } });
    fireEvent.click(within(offline).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/AS901/offline-result"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/offline-result"))!.body).toEqual({ approved: true, amount: "8.00", note: "supplier credited by email" });
  });

  it("只读权限：没有提交与取消按钮", async () => {
    serve(session(FINANCE), { path: "/api/admin/v1/supply/claims", body: [draft] });
    renderPage(<ClaimsPage />);
    expect(await screen.findByText("AS900")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "提交索赔" })).toBeNull();
    expect(screen.queryByRole("button", { name: /取\s*消/ })).toBeNull();
  });
  it("开关关着：顶部显示未开启说明，提交、登记线下结果与取消置灰；开着不显示（变更 5-#791）", async () => {
    const flags = (claims: boolean) => ({
      path: "/api/admin/v1/system/flag-status",
      body: [
        { key: "supply.enabled", enabled: true },
        { key: "supply.claims", enabled: claims },
      ],
    });
    serve(session(OPS), flags(false), { path: "/api/admin/v1/supply/claims", body: [draft, manual] });
    renderPage(<ClaimsPage />);
    expect(await screen.findByText(/供应商索赔未开启（开关 supply.enabled、supply.claims）/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "提交索赔" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "登记线下结果" }).hasAttribute("disabled")).toBe(true);
    for (const b of screen.getAllByRole("button", { name: /取\s*消/ })) expect(b.hasAttribute("disabled")).toBe(true);
    cleanup();
    vi.unstubAllGlobals();
    calls.length = 0;

    serve(session(OPS), flags(true), { path: "/api/admin/v1/supply/claims", body: [draft, manual] });
    renderPage(<ClaimsPage />);
    expect(await screen.findByText("AS900")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path.startsWith("/api/admin/v1/system/flag-status"))).toBe(true));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByText(/供应商索赔未开启/)).toBeNull();
    expect(screen.getByRole("button", { name: "提交索赔" }).hasAttribute("disabled")).toBe(false);
  });
});
