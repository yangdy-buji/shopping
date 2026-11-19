import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { AssetsPage } from "./AssetsPage";

const asset = {
  assetId: "7001",
  type: "IMAGE",
  sourceUrl: "https://img.supplier.example/p1/main.jpg",
  source: "SUPPLIER:42",
  sourceRef: "9001",
  licenseScopes: ["SITE"],
  status: "ACTIVE",
  usageCount: 1,
  version: 3,
  createdAt: "2026-11-19T08:00:00Z",
};

const session = { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["agent:asset"] } };

describe("素材库", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出素材与授权范围；改授权须二次确认后才提交", async () => {
    serve(
      {
        method: "PUT",
        path: "/api/admin/v1/agent/assets/7001/license",
        body: {
          asset: { ...asset, licenseScopes: ["SITE", "SOCIAL_ORGANIC"], version: 4 },
          affected: [],
        },
      },
      session,
      { path: "/api/admin/v1/agent/assets", body: { items: [asset], total: 1, page: 1, size: 20 } },
    );
    renderPage(<AssetsPage />);
    expect(await screen.findByText("https://img.supplier.example/p1/main.jpg")).toBeTruthy();
    expect(screen.getByText("SUPPLIER:42 · 9001")).toBeTruthy();
    expect(screen.getAllByText("站内商品页").length).toBeGreaterThan(0);

    fireEvent.click(await screen.findByRole("button", { name: "改授权" }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByLabelText("社媒发帖"));
    fireEvent.change(within(dialog).getByLabelText("授权依据"), { target: { value: "Supplier agreement allows social" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    // 二次确认前不提交
    const confirm = await screen.findByText("确认修改授权范围？");
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    const confirmDialog = confirm.closest(".ant-modal-content, .ant-modal-confirm") as HTMLElement;
    fireEvent.click(within(confirmDialog).getByRole("button", { name: "确认修改" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({
      licenseScopes: ["SITE", "SOCIAL_ORGANIC"],
      licenseNote: "Supplier agreement allows social",
      revoked: false,
      version: 3,
    });
  });

  it("内容红线检查：列出命中与原因", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/agent/content-check",
        body: {
          passed: false,
          redLinesApplied: true,
          ruleVersion: 2,
          violations: [
            {
              code: "CERT_CLAIM",
              ruleCode: "redline.cert.mark",
              matched: "FDA approved",
              start: 4,
              end: 16,
              messageKey: "AGT_CONTENT.CERT_CLAIM",
              message: "未经核实不能写认证或批准声明（如 FDA approved、UL listed）。",
            },
          ],
        },
      },
      session,
      { path: "/api/admin/v1/agent/assets", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<AssetsPage />);
    fireEvent.change(await screen.findByLabelText("要检查的文案"), { target: { value: "Our FDA approved lamp" } });
    fireEvent.click(screen.getByRole("button", { name: /检\s*查/ }));
    expect(await screen.findByText("未通过：1 处")).toBeTruthy();
    expect(screen.getByText("CERT_CLAIM")).toBeTruthy();
    expect(screen.getByText("FDA approved")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ text: "Our FDA approved lamp" });
  });
});
