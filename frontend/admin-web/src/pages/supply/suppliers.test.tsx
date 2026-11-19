import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { SuppliersPage } from "./SuppliersPage";
import { FINANCE, OPS, session, supplier } from "./supply.test-utils";

const connection = {
  id: "21",
  supplierId: "11",
  connectionId: "manual-main",
  providerCode: "manual",
  environment: "LIVE",
  status: "ACTIVE",
  healthStatus: "UP",
  credentialRef: "prod/supply/manual",
  version: 1,
};

describe("供应商与连接", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("维护权限：新建供应商可同时建虚拟仓，新建连接只能从未占用的连接里选", async () => {
    serve(
      session(OPS),
      { method: "POST", path: "/api/admin/v1/supply/suppliers/11/connections", body: connection },
      { method: "POST", path: "/api/admin/v1/supply/suppliers", body: supplier },
      { path: "/api/admin/v1/supply/suppliers/11/available-connections", body: ["manual-2"] },
      { path: "/api/admin/v1/supply/suppliers/11/connections", body: [connection] },
      { path: "/api/admin/v1/supply/supplier-warehouses", body: [] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<SuppliersPage />);
    expect(await screen.findByText("Acme Manual")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "新建供应商" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: "ACME" } });
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Acme Manual" } });
    fireEvent.click(within(dialog).getByText("同时新建虚拟仓"));
    fireEvent.change(await within(dialog).findByLabelText("发货地址"), { target: { value: "1 Supplier Way" } });
    fireEvent.change(within(dialog).getByLabelText("城市"), { target: { value: "Ontario" } });
    fireEvent.change(within(dialog).getByLabelText("州"), { target: { value: "CA" } });
    fireEvent.change(within(dialog).getByLabelText("邮编"), { target: { value: "91761" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/supply/suppliers")).toBe(true));
    const body = calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/supply/suppliers")!.body as Record<string, unknown>;
    expect(body.virtualWarehouse).toEqual({ line1: "1 Supplier Way", city: "Ontario", state: "CA", postalCode: "91761" });
    expect(body.warehouseId).toBeUndefined();

    fireEvent.click(screen.getByRole("button", { name: /expand row|展开行/i }));
    expect(await screen.findByText("manual-main")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "新建连接" }));
    dialog = await lastDialog();
    fireEvent.mouseDown(within(dialog).getAllByRole("combobox")[0]);
    fireEvent.click(await screen.findByTitle("manual-2"));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/suppliers/11/connections"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/connections"))!.body).toEqual({ connectionId: "manual-2" });
  });

  it("只读权限：看得到列表与连接，没有新建、编辑、停用", async () => {
    serve(
      session(FINANCE),
      { path: "/api/admin/v1/supply/suppliers/11/connections", body: [connection] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<SuppliersPage />);
    expect(await screen.findByText("Acme Manual")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /expand row|展开行/i }));
    expect(await screen.findByText("prod/supply/manual")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "新建供应商" })).toBeNull();
    expect(screen.queryByRole("button", { name: "新建连接" })).toBeNull();
    expect(screen.queryByRole("button", { name: /编\s*辑/ })).toBeNull();
  });
});
