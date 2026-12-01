import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { DisputesPage } from "./DisputesPage";

const usd = (amount: string) => ({ amount, currency: "USD" });
const row = (over: Record<string, unknown> = {}) => ({
  disputeNo: "DP1",
  payNo: "PAY1",
  txnNo: "TXN1",
  parentOrderNo: "P1",
  amount: usd("58.73"),
  reason: "fraudulent",
  status: "OPEN",
  channelStatus: "needs_response",
  evidenceDueBy: "2026-12-30T00:00:00Z",
  evidenceDraftReady: true,
  acceptPending: false,
  openedAt: "2026-12-22T00:00:00Z",
  ...over,
});
const detail = (over: Record<string, unknown> = {}) => ({
  dispute: row(over),
  evidenceDraft: { uncategorized_text: "not shipped" },
  paymentFacts: { cardLast4: "4242" },
  acceptedBy: "5",
  submissions: [{ submissionNo: "DE1", status: "SENT", fieldNames: ["uncategorized_text"], operatorId: "5" }],
});

describe("拒付", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列表按状态与单号筛选，详情保存草稿、提交证据、发起接受", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["product_description", "uncategorized_text"] },
      { method: "PUT", path: "/api/admin/v1/payment/disputes/DP1/evidence", body: detail() },
      { method: "POST", path: "/api/admin/v1/payment/disputes/DP1/evidence/submit", body: detail({ evidenceSubmittedAt: "2026-12-23T00:00:00Z" }) },
      { method: "POST", path: "/api/admin/v1/payment/disputes/DP1/accept", body: row({ acceptPending: true }) },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail() },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes?keyword=P1");
    expect(await screen.findByText("$58.73")).toBeTruthy();
    expect(screen.getByText("待举证")).toBeTruthy();
    // 拒付原因显示“说明（原码）”（变更 iteration-5 #758）
    expect(screen.getByText("盗刷 / 欺诈（fraudulent）")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("keyword=P1"))).toBe(true);

    await pick("状态", "胜诉");
    fireEvent.click(screen.getByRole("button", { name: /查\s?询/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("status=WON"))).toBe(true));

    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("4242")).toBeTruthy();
    expect(within(drawer).getByText("DE1")).toBeTruthy();
    expect(within(drawer).getByText("已提交")).toBeTruthy();
    expect(within(drawer).queryByText("SENT")).toBeNull();
    const text = await within(drawer).findByLabelText("商品描述");
    fireEvent.change(text, { target: { value: "Desk lamp" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      const put = calls.find((c) => c.method === "PUT");
      expect(put?.body).toEqual({ fields: { uncategorized_text: "not shipped", product_description: "Desk lamp" } });
    });

    fireEvent.click(within(drawer).getByRole("button", { name: "提交证据" }));
    fireEvent.click(await screen.findByRole("button", { name: "OK" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/evidence/submit"))).toBe(true));

    fireEvent.click(within(drawer).getByRole("button", { name: "发起接受" }));
    const oks = await screen.findAllByRole("button", { name: "OK" });
    fireEvent.click(oks[oks.length - 1]);
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/accept"))).toBe(true));
  });

  it("详情显示卡校验（来自支付事实），部分匹配橙色，原始码不单独成行", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["uncategorized_text"] },
      {
        path: "/api/admin/v1/payment/disputes/DP1",
        body: {
          ...detail(),
          paymentFacts: {
            cardLast4: "4242",
            avsCheck: "PARTIAL",
            avsAddressLine1: "MATCH",
            avsPostalCode: "UNAVAILABLE",
            avsRaw: "B",
            cvcCheck: "NO_MATCH",
            cvcRaw: "N",
            threeDSecure: "ATTEMPTED",
            threeDSecureLiabilityShift: "false",
            riskLevel: "elevated",
          },
        },
      },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("卡校验")).toBeTruthy();
    const tag = (text: string) => within(drawer).getByText(text).closest(".ant-tag");
    expect(tag("地址：匹配")?.className).toContain("green");
    expect(tag("邮编：不可用")).toBeTruthy();
    expect(tag("安全码：不匹配")?.className).toContain("red");
    expect(tag("3DS：已尝试")?.className).toContain("orange");
    expect(tag("责任未转移")).toBeTruthy();
    expect(within(drawer).getByText("渠道风险等级")).toBeTruthy();
    expect(within(drawer).queryByText("avsRaw")).toBeNull();
    expect(within(drawer).queryByText("cvcCheck")).toBeNull();
  });

  it("历史拒付没有卡校验记录时显示 —", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["uncategorized_text"] },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail() },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    const label = await within(drawer).findByText("卡校验");
    const cell = label.closest("th")?.nextElementSibling as HTMLElement;
    expect(cell.textContent).toBe("—");
  });

  it("接受待复核时显示复核按钮，已结案锁定证据", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["uncategorized_text"] },
      { method: "POST", path: "/api/admin/v1/payment/disputes/DP1/accept/review", status: 403, body: { code: "PAY_DISPUTE_REVIEW_REQUIRED", message: "A different reviewer must approve this action." } },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail({ acceptPending: true }) },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row({ acceptPending: true, status: "UNDER_REVIEW" })], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    expect(await screen.findByText("接受待复核")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: "复核通过" }));
    expect(await screen.findByText("A different reviewer must approve this action.")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: /驳\s?回/ }));
    await waitFor(() =>
      expect(calls.filter((c) => c.path.endsWith("/accept/review")).map((c) => c.body)).toEqual([
        { approved: true },
        { approved: false },
      ]),
    );
  });

  it("生成证据草稿：只补空字段并提示需人工补充的来源，可覆盖重新生成", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["product_description", "shipping_address"] },
      {
        method: "POST",
        path: "/api/admin/v1/payment/disputes/DP1/evidence/assemble",
        body: {
          detail: detail(),
          filledFields: ["shipping_address", "mystery_field"],
          unavailable: ["customer_purchase_ip", "something_else"],
        },
      },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail() },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: "生成证据草稿" }));
    expect(await screen.findByText(/已填入 2 项：收货地址、mystery_field；需人工补充：下单 IP、something_else/)).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "重新生成（覆盖）" }));
    fireEvent.click(await screen.findByRole("button", { name: "OK" }));
    await waitFor(() =>
      expect(calls.filter((c) => c.path.endsWith("/evidence/assemble")).map((c) => c.body)).toEqual([
        { overwrite: false },
        { overwrite: true },
      ]),
    );
  });

  it("生成证据草稿失败时提示错误", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["uncategorized_text"] },
      {
        method: "POST",
        path: "/api/admin/v1/payment/disputes/DP1/evidence/assemble",
        status: 409,
        body: { code: "PAY_DISPUTE_STATE", message: "This dispute can't be changed right now." },
      },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail() },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: "生成证据草稿" }));
    expect(await screen.findByText("This dispute can't be changed right now.")).toBeTruthy();
  });

  it("已结案的拒付证据与接受按钮不可用", async () => {
    serve(
      { path: "/api/admin/v1/payment/disputes/evidence-fields", body: ["uncategorized_text"] },
      { path: "/api/admin/v1/payment/disputes/DP1", body: detail({ status: "LOST", evidenceDraftReady: false }) },
      { path: "/api/admin/v1/payment/disputes", body: { items: [row({ status: "LOST" })], total: 1, page: 1, size: 20 } },
    );
    renderPage(<DisputesPage />, "/payment/disputes");
    fireEvent.click(await screen.findByRole("button", { name: "DP1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("已锁定")).toBeTruthy();
    expect((within(drawer).getByRole("button", { name: "保存草稿" }) as HTMLButtonElement).disabled).toBe(true);
    expect((within(drawer).getByRole("button", { name: "发起接受" }) as HTMLButtonElement).disabled).toBe(true);
  });
});
