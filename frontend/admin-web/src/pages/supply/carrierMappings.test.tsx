import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { CarrierMappingsPage } from "./CarrierMappingsPage";
import { FINANCE, OPS, session, supplier } from "./supply.test-utils";

const mapping = { id: "71", supplierId: "11", extCarrierName: "yun express", carrierCode: "USPS", active: true };

async function pickSupplier() {
  fireEvent.mouseDown((await screen.findAllByRole("combobox"))[0]);
  fireEvent.click((await screen.findAllByTitle("Acme Manual")).at(-1)!);
}

describe("承运商映射", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("维护权限：选供应商后看映射、停用即保存 active = false", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/carrier-mappings", body: { ...mapping, active: false } },
      { path: "/api/admin/v1/supply/carrier-mappings/carriers", body: [{ carrierCode: "USPS", name: "USPS" }] },
      { path: "/api/admin/v1/supply/carrier-mappings", body: [mapping] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<CarrierMappingsPage />);
    await pickSupplier();
    expect(await screen.findByText("yun express")).toBeTruthy();
    expect(screen.getByRole("button", { name: "新增映射" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /停\s*用/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/carrier-mappings"))).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ supplierId: "11", extCarrierName: "yun express", carrierCode: "USPS", active: false });
  });

  it("只读权限：没有新增、编辑、停用", async () => {
    serve(
      session(FINANCE),
      { path: "/api/admin/v1/supply/carrier-mappings/carriers", body: [{ carrierCode: "USPS", name: "USPS" }] },
      { path: "/api/admin/v1/supply/carrier-mappings", body: [mapping] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<CarrierMappingsPage />);
    await pickSupplier();
    expect(await screen.findByText("yun express")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "新增映射" })).toBeNull();
    expect(screen.queryByRole("button", { name: /停\s*用/ })).toBeNull();
  });
});
