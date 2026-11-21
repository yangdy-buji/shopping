import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { BioPage } from "./BioPage";

const entries = [
  { entryId: "91", accountId: "31", position: 0, title: "Neck fan", shortLinkId: "5", shortUrl: "https://go.example.test/AbC123", source: "AUTO", status: "ACTIVE", visible: true, version: 0, endsAt: "2026-12-01T00:00:00Z" },
  { entryId: "92", accountId: "31", position: 100, title: "Old deal", shortLinkId: "6", shortUrl: "https://go.example.test/Old001", source: "MANUAL", status: "HIDDEN", visible: false, version: 2 },
];

const session = { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["growth:read", "growth:edit"] } };

describe("主页链接（平台 SPI G4）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出条目、来源与是否展示；隐藏的可重新启用", async () => {
    serve(
      session,
      { path: "/api/admin/v1/growth/status", body: { enabled: true, bio: true } },
      { method: "PUT", path: "/api/admin/v1/growth/accounts/31/bio/92", body: { ...entries[1], status: "ACTIVE" } },
      { path: "/api/admin/v1/growth/accounts/31/bio", body: entries },
      { path: "/api/admin/v1/growth/accounts", body: [{ accountId: "31", platform: "INSTAGRAM", handle: "vsmall", status: "ACTIVE", version: 0 }] },
    );
    renderPage(<BioPage accountId="31" />);
    expect(await screen.findByText("https://go.example.test/AbC123")).toBeTruthy();
    expect(screen.getByText("发布后自动置顶")).toBeTruthy();
    expect(await screen.findByText(/@vsmall/)).toBeTruthy();
    const old = screen.getByText("Old deal").closest("tr") as HTMLElement;
    expect(within(old).getByText("已隐藏")).toBeTruthy();
    fireEvent.click(within(old).getByRole("button", { name: /启\s?用/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ version: 2, status: "ACTIVE" });
  });

  it("添加链接：标题与站内路径", async () => {
    serve(
      session,
      { path: "/api/admin/v1/growth/status", body: { enabled: true, bio: false } },
      { method: "POST", path: "/api/admin/v1/growth/accounts/31/bio", body: entries[0] },
      { path: "/api/admin/v1/growth/accounts/31/bio", body: [] },
      { path: "/api/admin/v1/growth/accounts", body: [] },
    );
    renderPage(<BioPage accountId="31" />);
    expect(await screen.findByText(/开关 growth.bio/)).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "添加链接" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("标题"), { target: { value: "Shop all fans" } });
    fireEvent.change(within(dialog).getByLabelText(/站内路径/), { target: { value: "/search?q=fan" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ title: "Shop all fans", targetPath: "/search?q=fan", position: 100 });
  });
});
