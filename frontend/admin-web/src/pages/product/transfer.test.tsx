import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { attributes, categories } from "./fixtures";
import { OffersPage } from "./OffersPage";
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

  it("导入成功无问题；接口失败与坏文件给提示", async () => {
    let fail = false;
    const ok = { submissionNo: "LS2", externalRef: "XFER-US-302", revision: 3, status: "PENDING_REVIEW", issues: [], droppedAttributes: [], markdown: "---" };
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/import/category-suggestions", body: [{ categoryId: "11", path: "Appliances > Window AC", score: 1 }] },
      { path: "/api/admin/v1/catalog/categories", body: categories },
    );
    const base = globalThis.fetch as ReturnType<typeof vi.fn>;
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string, init?: RequestInit) => {
        if (String(url).endsWith("/product-library/import")) {
          calls.push({ method: "POST", path: String(url) });
          return fail
            ? new Response(JSON.stringify({ code: "COMMON_INTERNAL", message: "Server error" }), { status: 500, headers: { "content-type": "application/json" } })
            : new Response(JSON.stringify(ok), { status: 200, headers: { "content-type": "application/json" } });
        }
        return base(url, init);
      }),
    );
    renderPage(<TransferImportModal open onClose={() => {}} />);
    const input = await screen.findByLabelText("导出文件");
    fireEvent.change(input, { target: { files: [new File(["not json"], "bad.json")] } });
    expect(await screen.findByText("文件读取失败")).toBeTruthy();

    const bare = { format: "product-transfer/v1", sourceSite: "US", sourceProductId: 302, title: "Plain" };
    fireEvent.change(input, { target: { files: [new File([JSON.stringify(bare)], "p.json")] } });
    expect(await screen.findByText(/Plain/)).toBeTruthy();
    await screen.findByText("Appliances > Window AC");
    fireEvent.click(screen.getByRole("button", { name: "导入为待审核草稿" }));
    expect(await screen.findByText("发品提交 LS2（修订 3）：PENDING_REVIEW")).toBeTruthy();
    expect(screen.queryByText(/本站类目没有/)).toBeNull();

    fail = true;
    fireEvent.click(screen.getByRole("button", { name: "导入为待审核草稿" }));
    expect(await screen.findByText("Server error")).toBeTruthy();
  });

  it("产品库：导出下载 JSON，导入对话框可打开与关闭", async () => {
    const family = { familyId: "201", categoryId: "11", brandId: "8", brandName: "Coolio", name: "Breeze 8000", variantAttrIds: [], status: "ACTIVE", productCount: 1, version: 0 };
    serve(
      { path: "/api/admin/v1/product-library/products/301/export", body: doc },
      { path: "/api/admin/v1/product-library/families", body: { items: [family], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/product-library/products", body: { items: [{ productId: "301", familyId: "201", title: "Breeze Black", status: "ACTIVE", variantAttrs: [] }], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/catalog/brands", body: [] },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    const createObjectURL = vi.fn(() => "blob:x");
    const revokeObjectURL = vi.fn();
    vi.stubGlobal("URL", Object.assign(URL, { createObjectURL, revokeObjectURL }));
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    renderPage(<OffersPage />);
    fireEvent.click(screen.getByRole("tab", { name: "产品库" }));
    fireEvent.click(await screen.findByText("Breeze 8000"));
    fireEvent.click(await screen.findByRole("button", { name: /导\s*出/ }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(createObjectURL).toHaveBeenCalled();
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:x");
    click.mockRestore();

    fireEvent.click(screen.getByRole("button", { name: "导入产品" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByLabelText("导出文件")).toBeTruthy();
    fireEvent.click(within(dialog.closest(".ant-modal") ?? dialog).getByRole("button", { name: /close|关闭/i }));
  });
});
