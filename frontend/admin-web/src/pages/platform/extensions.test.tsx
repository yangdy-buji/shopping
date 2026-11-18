import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ExtensionsPage } from "./ExtensionsPage";

const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "8", displayName: "Ops", permissions } });

const packages = [
  { code: "platform", type: "platform", critical: false, state: "ACTIVE", disabledInConfig: false, calls1h: 12, failures1h: 0, failureRate1h: 0 },
  {
    code: "template",
    version: "0.1.0",
    type: "connector",
    critical: false,
    state: "ACTIVE",
    disabledInConfig: false,
    providers: ["TemplateProvider:template"],
    calls1h: 4,
    failures1h: 1,
    failureRate1h: 0.25,
    lastFailureAt: "2026-11-17T10:00:00Z",
    lastFailure: "EchoProvider · timeout",
  },
  { code: "stripe", version: "1.0.0", type: "connector", critical: true, state: "ACTIVE", disabledInConfig: false, calls1h: 0, failures1h: 0, failureRate1h: 0 },
  { code: "test-broken", version: "0.0.1", type: "connector", critical: false, state: "FAILED", disabledInConfig: false, error: "broken plugin cannot initialize", calls1h: 0 },
  { code: "old", version: "0.0.1", type: "connector", critical: false, state: "DISABLED", disabledInConfig: true, calls1h: 0 },
];

const identities = [
  { code: "2c", name: "面向消费者", status: "ACTIVE", version: 1, configured: true },
  { code: "vsmall.2c", name: "站点 vsmall.cc", parentCode: "2c", status: "ACTIVE", version: 1, configured: true },
  { code: "self.vsmall.2c", name: "自营", parentCode: "vsmall.2c", status: "ACTIVE", version: 3, configured: false },
];

const config = {
  code: "2c",
  chain: ["2c"],
  entries: [{ path: "capabilities.tax.providers", value: "stripe-tax", from: "2c", inherited: false }],
};
const selfConfig = {
  code: "self.vsmall.2c",
  chain: ["self.vsmall.2c", "vsmall.2c", "2c"],
  entries: [
    { path: "capabilities.tax.providers", value: "stripe-tax", from: "2c", inherited: true },
    { path: "settings.returnAddressId", value: "1", from: "self.vsmall.2c", inherited: false },
  ],
};

describe("扩展与接入", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出包的状态、调用统计与最近错误；加载失败的包不能操作，停用的包可以启用", async () => {
    serve(session(["spi:read", "spi:manage"]), { path: "/api/admin/v1/spi/packages", body: packages });
    renderPage(<ExtensionsPage />);
    expect(await screen.findByText("template")).toBeTruthy();
    expect(screen.getByText("25.0% (1)")).toBeTruthy();
    expect(screen.getByText(/EchoProvider · timeout/)).toBeTruthy();
    expect(screen.getByText("broken plugin cannot initialize")).toBeTruthy();
    const brokenRow = screen.getAllByRole("row").find((r) => within(r).queryByText("test-broken"))!;
    expect(within(brokenRow).queryByRole("button")).toBeNull();
    const platformRow = screen.getAllByRole("row").find((r) => within(r).queryByText("platform"))!;
    expect(within(platformRow).getByText("平台默认")).toBeTruthy();
    expect(within(platformRow).queryByRole("button")).toBeNull();
    const oldRow = screen.getAllByRole("row").find((r) => within(r).queryByText("old"))!;
    expect(within(oldRow).getByRole("button", { name: /启\s*用/ })).toBeTruthy();
  });

  it("停用普通包写原因；关键包要输入编码才能停用", async () => {
    serve(
      session(["spi:read", "spi:manage"]),
      { method: "POST", path: "/api/admin/v1/spi/packages/template/disable", body: { ...packages[0], state: "DISABLED", disabledInConfig: true } },
      { method: "POST", path: "/api/admin/v1/spi/packages/stripe/disable", body: { ...packages[1], state: "DISABLED", disabledInConfig: true } },
      { path: "/api/admin/v1/spi/packages", body: packages },
    );
    renderPage(<ExtensionsPage />);
    await screen.findByText("template");
    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("template"))!;
    fireEvent.click(within(row).getByRole("button", { name: /停\s*用/ }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/原因/), { target: { value: "incident" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /停\s*用/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/template/disable"))?.body).toEqual({ reason: "incident" }),
    );

    const stripeRow = screen.getAllByRole("row").find((r) => within(r).queryByText("stripe"))!;
    fireEvent.click(within(stripeRow).getByRole("button", { name: /停\s*用/ }));
    dialog = await lastDialog();
    expect(within(dialog).getByText(/这是关键包/)).toBeTruthy();
    const ok = within(dialog).getByRole("button", { name: /停\s*用/ }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText(/输入包编码/), { target: { value: "strip" } });
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText(/输入包编码/), { target: { value: "stripe" } });
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/stripe/disable"))?.body).toEqual({ confirmCode: "stripe" }),
    );
  });

  it("没有 spi:manage 时只读", async () => {
    serve(session(["spi:read"]), { path: "/api/admin/v1/spi/packages", body: packages });
    renderPage(<ExtensionsPage />);
    expect(await screen.findByText("template")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /停\s*用/ })).toBeNull();
  });

  it("业务身份树与合并后的配置标出来源；有权限可以新增与停用身份", async () => {
    serve(
      session(["spi:read", "biz-identity:manage"]),
      { method: "POST", path: "/api/admin/v1/spi/biz-identities/self.vsmall.2c/disable", body: { code: "self.vsmall.2c", status: "DISABLED", version: 4 } },
      { method: "POST", path: "/api/admin/v1/spi/biz-identities", body: { code: "s1024.vsmall.2c", name: "商家", status: "ACTIVE", version: 1 } },
      { path: "/api/admin/v1/spi/biz-identities/self.vsmall.2c/config", body: selfConfig },
      { path: "/api/admin/v1/spi/biz-identities/2c/config", body: config },
      { path: "/api/admin/v1/spi/biz-identities", body: identities },
      { path: "/api/admin/v1/spi/packages", body: packages },
    );
    renderPage(<ExtensionsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "业务身份" }));
    expect(await screen.findByText("capabilities.tax.providers")).toBeTruthy();
    expect(screen.getByText("本身份")).toBeTruthy();

    fireEvent.click(screen.getByText("自营"));
    expect(await screen.findByText("继承自 2c")).toBeTruthy();
    expect(screen.getByText("self.vsmall.2c → vsmall.2c → 2c")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "停用身份" }));
    const okButtons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
    fireEvent.click(okButtons[okButtons.length - 1]);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/self.vsmall.2c/disable"))?.body).toEqual({ version: 3 }),
    );

    fireEvent.click(screen.getByRole("button", { name: "新增业务身份" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: " s1024.vsmall.2c " } });
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "商家" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /新\s*增/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/biz-identities"))?.body).toEqual({
        code: "s1024.vsmall.2c",
        name: "商家",
      }),
    );
  });

  it("没有 biz-identity:manage 时不能新增或停用身份", async () => {
    serve(
      session(["spi:read"]),
      { path: "/api/admin/v1/spi/biz-identities/2c/config", body: config },
      { path: "/api/admin/v1/spi/biz-identities", body: identities },
      { path: "/api/admin/v1/spi/packages", body: packages },
    );
    renderPage(<ExtensionsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "业务身份" }));
    expect(await screen.findByText("capabilities.tax.providers")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "新增业务身份" })).toBeNull();
    expect(screen.queryByRole("button", { name: "停用身份" })).toBeNull();
  });
});
