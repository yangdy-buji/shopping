import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { BindingsPage } from "./BindingsPage";
import { FINANCE, OPS, session, supplier } from "./supply.test-utils";

const binding = {
  bindingId: "51",
  offerId: "7001",
  supplierId: "11",
  sourceVariantId: "41",
  extVariantId: "MUG-1-R",
  packQty: 2,
  priority: 1,
  warehouseId: "900",
  active: true,
  stockCap: "100",
};

describe("商品绑定", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("维护权限：列出绑定并可停用（带 offerId）", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/bindings/51/unbind", body: { ...binding, active: false } },
      { path: "/api/admin/v1/supply/bindings", body: [binding] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<BindingsPage />);
    expect(await screen.findByText("MUG-1-R")).toBeTruthy();
    expect(screen.getByRole("button", { name: "新建绑定" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /停\s*用/ }));
    fireEvent.click(await screen.findByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.includes("/bindings/51/unbind?offerId=7001"))).toBe(true));
  });

  it("只读权限：没有新建与停用", async () => {
    serve(session(FINANCE), { path: "/api/admin/v1/supply/bindings", body: [binding] }, { path: "/api/admin/v1/supply/suppliers", body: [supplier] });
    renderPage(<BindingsPage />);
    expect(await screen.findByText("MUG-1-R")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "新建绑定" })).toBeNull();
    expect(screen.queryByRole("button", { name: /停\s*用/ })).toBeNull();
  });
});
