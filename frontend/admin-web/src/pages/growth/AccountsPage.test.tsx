import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { AccountsPage } from "./AccountsPage";

const session = { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["growth:read", "growth:account"] } };
const status = { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: false, renderAvailable: false } };
const account = { accountId: "31", platform: "PINTEREST", handle: "vsmallshop", status: "ACTIVE", dailyCap: 3, version: 0, warmingUp: false };
const links = [
  { providerCode: "ayrshare", providerName: "Ayrshare", primary: true, available: true, status: "LINKED", accountRef: "pinterest", handle: "vsmallshop" },
  { providerCode: "zernio", providerName: "Zernio", primary: false, available: true, status: "NONE" },
];

describe("社媒账号授权（G3）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("授权管理：列出主用、备用的授权状态，去授权在新窗口打开聚合服务的链接", async () => {
    const open = vi.fn();
    vi.stubGlobal("open", open);
    serve(
      session,
      status,
      { path: "/api/admin/v1/growth/accounts/31/links/zernio/connect", method: "POST", body: { url: "https://zernio.example/oauth/pinterest" } },
      { path: "/api/admin/v1/growth/accounts/31/links", body: links },
      { path: "/api/admin/v1/growth/accounts", body: [account] },
    );
    renderPage(<AccountsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "授权管理" }));
    expect(await screen.findByText("已授权")).toBeTruthy();
    expect(screen.getByText("主用")).toBeTruthy();
    expect(screen.getByText("未授权")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "去授权" }));
    await waitFor(() => expect(open).toHaveBeenCalledWith("https://zernio.example/oauth/pinterest", "_blank", "noopener"));
    expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/links/zernio/connect"))).toBe(true);
  });

  it("授权回调：带 link、provider、state 回到本页时自动完成并带上聚合服务的账号 id", async () => {
    serve(
      session,
      status,
      { path: "/api/admin/v1/growth/accounts/31/links/zernio/complete", method: "POST", body: links },
      { path: "/api/admin/v1/growth/accounts", body: [account] },
    );
    renderPage(<AccountsPage />, "/growth/accounts?link=31&provider=zernio&state=sig.abc&connected=pinterest&accountId=acc_1");
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/links/zernio/complete"))).toBe(true));
    const c = calls.find((x) => x.path.endsWith("/links/zernio/complete"));
    expect(c?.body).toEqual({ state: "sig.abc", accountRef: "acc_1" });
    expect(await screen.findByText("授权已完成")).toBeTruthy();
  });
});
