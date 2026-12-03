import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { categories } from "./fixtures";
import { TransferImportModal } from "./TransferImportModal";

const doc = {
  format: "product-transfer/v1",
  sourceSite: "US",
  sourceProductId: 301,
  categoryPath: ["Appliances", "Window AC"],
  title: "Breeze Black",
  packageDimsIn: [20, 16, 14],
};

describe("商品导入（中国站 §5.11 第 1 条）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("选导出文件 → 按推荐类目与文件里的尺寸导入为待审核草稿", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/import/category-suggestions", body: [{ categoryId: "11", path: "Appliances > Window AC", score: 1 }] },
      {
        method: "POST",
        path: "/api/admin/v1/product-library/import",
        body: {
          submissionNo: "LS1",
          externalRef: "XFER-US-301",
          revision: 1,
          status: "VALIDATION_FAILED",
          issues: [{ code: "IMAGE_FETCH_FAILED", severity: "ERROR", path: "images[0].url", message: "The image can't be used." }],
          droppedAttributes: ["us_only"],
          markdown: "---",
        },
      },
      { path: "/api/admin/v1/catalog/categories", body: categories },
    );
    renderPage(<TransferImportModal open onClose={() => {}} />);
    const file = new File([JSON.stringify(doc)], "product-301.json", { type: "application/json" });
    fireEvent.change(await screen.findByLabelText("导出文件"), { target: { files: [file] } });
    expect(await screen.findByText("Appliances > Window AC")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "导入为待审核草稿" }));
    expect(await screen.findByText("images[0].url: The image can't be used.")).toBeTruthy();
    expect(screen.getByText("本站类目没有、未带过来的属性：us_only")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/import"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/import"))!.body).toMatchObject({
      document: { sourceProductId: 301 },
      categoryId: "11",
      packageDimsIn: [20, 16, 14],
    });
  });

  it("不是导出文件时提示，不调接口", async () => {
    serve({ path: "/api/admin/v1/catalog/categories", body: categories });
    renderPage(<TransferImportModal open onClose={() => {}} />);
    const file = new File(['{"format":"other"}'], "x.json", { type: "application/json" });
    fireEvent.change(await screen.findByLabelText("导出文件"), { target: { files: [file] } });
    expect(await screen.findByText("不是商品导出文件")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("category-suggestions"))).toBe(false);
  });
});
