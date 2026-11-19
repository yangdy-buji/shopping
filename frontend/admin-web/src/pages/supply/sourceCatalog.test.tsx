import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { SourceCatalogPage } from "./SourceCatalogPage";
import { FINANCE, OPS, session, supplier } from "./supply.test-utils";

const candidate = {
  sourceProductId: "31",
  supplierId: "11",
  extProductId: "MUG-1",
  title: "Ceramic mug",
  curationStatus: "CANDIDATE",
  variants: [{ sourceVariantId: "41", extVariantId: "MUG-1-R", cost: "6.00", status: "ACTIVE" }],
};
const checks = {
  sourceProductId: "31",
  overall: "FAIL",
  checks: [
    { code: "WEIGHT_DIMENSIONS", result: "FAIL", detail: "missing weight or dimensions: MUG-1-R" },
    { code: "BRAND", result: "PASS", detail: "" },
  ],
};

describe("货源选品", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("维护权限：看自动校验后通过；目录搜索提示额度与缓存并可加入候选", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/catalog/31/approve", body: { ...candidate, curationStatus: "APPROVED" } },
      { method: "POST", path: "/api/admin/v1/supply/catalog/import", body: candidate },
      { path: "/api/admin/v1/supply/catalog/search", body: { items: [{ extProductId: "CJ-9", title: "Steel bottle", minCost: "3.10", variantCount: 2, imported: false }], page: 1, hasMore: false, cached: true } },
      { path: "/api/admin/v1/supply/catalog/31/checks", body: checks },
      { path: "/api/admin/v1/supply/catalog/31", body: candidate },
      { path: "/api/admin/v1/supply/source-products", body: [candidate] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<SourceCatalogPage />);
    fireEvent.click(await screen.findByRole("button", { name: /详\s*情/ }));
    expect(await screen.findByText("missing weight or dimensions: MUG-1-R")).toBeTruthy();
    expect(screen.getByText("重量与尺寸")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: /通\s*过/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/catalog/31/approve"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "目录搜索" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/每次搜索消耗供应商的调用额度/)).toBeTruthy();
    fireEvent.mouseDown(within(dialog).getAllByRole("combobox")[0]);
    fireEvent.click((await screen.findAllByTitle("Acme Manual")).at(-1)!);
    fireEvent.change(within(dialog).getByPlaceholderText("关键词"), { target: { value: "bottle" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /搜\s*索/ }));
    expect(await within(dialog).findByText("结果来自缓存，未消耗额度")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "加入候选" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/catalog/import"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/catalog/import"))!.body).toEqual({ supplierId: "11", extProductId: "CJ-9" });
  });

  it("只读权限：能看校验结果，没有登记、搜索、通过与驳回", async () => {
    serve(
      session(FINANCE),
      { path: "/api/admin/v1/supply/catalog/31/checks", body: checks },
      { path: "/api/admin/v1/supply/catalog/31", body: candidate },
      { path: "/api/admin/v1/supply/source-products", body: [candidate] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<SourceCatalogPage />);
    fireEvent.click(await screen.findByRole("button", { name: /详\s*情/ }));
    expect(await screen.findByText("missing weight or dimensions: MUG-1-R")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "登记货源" })).toBeNull();
    expect(screen.queryByRole("button", { name: "目录搜索" })).toBeNull();
    expect(screen.queryByRole("button", { name: /通\s*过/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /驳\s*回/ })).toBeNull();
  });
});
