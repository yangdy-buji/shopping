import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { ConfigPage } from "./ConfigPage";

const flags = [
  { key: "payment.reconcile", enabled: false, description: "渠道日对账定时任务", version: 3, updatedBy: "0", updatedAt: "2026-11-03T01:00:00Z" },
  { key: "site.legal-pages", enabled: true, rules: '{"envs":["prod"]}', description: "Legal pages", version: 1, updatedBy: "0" },
];
const configs = [
  { key: "trade.address-change.max", value: "2", valueType: "INT", description: "改地址次数上限", sensitive: false, version: 5, updatedBy: "0" },
  { key: "x.api-key", value: "****abcd", valueType: "STRING", description: "secret", sensitive: true, version: 0, updatedBy: "0" },
];

const okButton = async () => {
  const buttons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return buttons[buttons.length - 1];
};

describe("参数与功能开关", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("切换开关需确认并带版本号", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/system/feature-flags/payment.reconcile", body: { key: "payment.reconcile", oldValue: "off", newValue: "on", version: 4 } },
      { path: "/api/admin/v1/system/feature-flags", body: flags },
      { path: "/api/admin/v1/system/configs", body: configs },
    );
    renderPage(<ConfigPage />);
    expect(await screen.findByText("payment.reconcile")).toBeTruthy();
    expect(screen.getByText('{"envs":["prod"]}')).toBeTruthy();
    fireEvent.click(screen.getByRole("switch", { name: "切换 payment.reconcile" }));
    expect((await screen.findAllByText("打开功能开关 payment.reconcile？")).length).toBeGreaterThan(0);
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.click(await okButton());
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: true, version: 3 }));
  });

  it("搜索、修改参数（旧值 → 新值确认），敏感参数不可在此修改", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/system/configs/trade.address-change.max", body: { key: "trade.address-change.max", oldValue: "2", newValue: "3", version: 6 } },
      { path: "/api/admin/v1/system/feature-flags", body: flags },
      { path: "/api/admin/v1/system/configs", body: configs },
    );
    renderPage(<ConfigPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "运行参数" }));
    expect(await screen.findByText("trade.address-change.max")).toBeTruthy();
    expect(screen.getByText(/已掩码/)).toBeTruthy();
    const rows = screen.getAllByRole("row");
    const secretRow = rows.find((r) => within(r).queryByText("x.api-key"))!;
    expect((within(secretRow).getByRole("button", { name: /修\s*改/ }) as HTMLButtonElement).disabled).toBe(true);

    fireEvent.change(screen.getByPlaceholderText("按键名或说明搜索"), { target: { value: "address" } });
    await waitFor(() => expect(screen.queryByText("x.api-key")).toBeNull());

    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("trade.address-change.max"))!;
    fireEvent.click(within(row).getByRole("button", { name: /修\s*改/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText(/^值/), { target: { value: "3" } });
    fireEvent.change(within(dialog).getByLabelText(/修改原因/), { target: { value: "UAT" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect((await screen.findAllByText("修改参数 trade.address-change.max？")).length).toBeGreaterThan(0);
    fireEvent.click(await okButton());
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ value: "3", version: 5, reason: "UAT" }),
    );
  });
});
