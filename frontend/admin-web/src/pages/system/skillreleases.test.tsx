import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { SkillReleasesPage } from "./SkillReleasesPage";

const base = "/api/admin/v1/listing/skill-releases";
const session = { path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["listing:skill:release"] } };
const overview = {
  path: `${base}/overview`,
  body: {
    buildVersion: "1.5.0",
    servedVersion: "1.4.0",
    configuredBaseUrl: "",
    passRateDays: 30,
    passRates: [{ clientType: "MCP", firstSubmissions: 4, passed: 3 }],
  },
};
const staged = (publishedBy: string) => ({
  version: "1.5.0",
  major: 1,
  specVersion: "listing-md/v1",
  archiveSha256: "abcdef0123456789",
  baseUrl: "https://open.example.test",
  changelog: "- serviceOptions now takes effect",
  status: "STAGED",
  publishedBy,
  downloadCount: 0,
});
const published = { ...staged("1"), version: "1.4.0", status: "PUBLISHED", approvedBy: "2", downloadCount: 12 };

describe("发品技能包发布", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("总览、通过率与首版提示", async () => {
    serve(session, overview, { path: base, body: [] });
    renderPage(<SkillReleasesPage />);
    expect(await screen.findByText("还没有发布过版本")).toBeTruthy();
    expect(await screen.findByText("75%")).toBeTruthy();
    expect(screen.getByText("MCP")).toBeTruthy();
  });

  it("未配置公网地址时暂存要填写", async () => {
    serve(session, overview, { method: "POST", path: base, body: staged("2") }, { path: base, body: [] });
    renderPage(<SkillReleasesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "暂存当前版本" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("公网地址"), { target: { value: "https://open.example.test" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /暂\s*存/ }));
    await waitFor(() => expect(calls.find((c) => c.method === "POST")?.body).toEqual({ baseUrl: "https://open.example.test" }));
  });

  it("暂存被拒（版本已发布 409）后按钮立即结束转圈（回调不返回 message 的 thenable）", async () => {
    serve(
      session,
      { ...overview, body: { ...overview.body, configuredBaseUrl: "https://open.example.test" } },
      { method: "POST", path: base, status: 409, body: { code: "LISTING_SKILL_VERSION_PUBLISHED", message: "This version is already published" } },
      { path: base, body: [] },
    );
    renderPage(<SkillReleasesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "暂存当前版本" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: /暂\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    await waitFor(() => expect(within(dialog).getByRole("button", { name: /暂\s*存/ }).className).not.toContain("ant-btn-loading"));
  });

  it("另一名员工复核：带校验和发布", async () => {
    serve(
      session,
      overview,
      { method: "POST", path: `${base}/1.5.0/approve`, body: { ...staged("1"), status: "PUBLISHED" } },
      { path: `${base}/1.5.0/files`, body: [{ path: "SKILL.md", size: 10, sha256: "x" }] },
      { path: base, body: [staged("1"), published] },
    );
    renderPage(<SkillReleasesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /复\s*核/ }));
    expect(await screen.findByText("SKILL.md")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "通过并发布" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/approve"))?.body).toEqual({ archiveSha256: "abcdef0123456789" }));
  });

  it("发布人看不到通过按钮", async () => {
    serve(session, overview, { path: `${base}/1.5.0/files`, body: [] }, { path: base, body: [staged("2")] });
    renderPage(<SkillReleasesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /复\s*核/ }));
    expect(await screen.findByText("这是你暂存的版本，需由另一名员工复核。")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "通过并发布" })).toBeNull();
  });

  it("驳回须填原因；废弃需确认", async () => {
    serve(
      session,
      overview,
      { method: "POST", path: `${base}/1.5.0/reject`, body: { ...staged("1"), status: "REJECTED" } },
      { method: "POST", path: `${base}/1.4.0/deprecate`, body: { ...published, status: "DEPRECATED" } },
      { path: `${base}/1.5.0/files`, body: [] },
      { path: base, body: [staged("1"), published] },
    );
    renderPage(<SkillReleasesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /复\s*核/ }));
    fireEvent.click(await screen.findByRole("button", { name: /驳\s*回/ }));
    const dialog = (await screen.findByText("驳回 1.5.0")).closest(".ant-modal") as HTMLElement;
    fireEvent.change(within(dialog).getByLabelText("驳回原因"), { target: { value: "CHANGELOG 不对" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /驳\s*回/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/reject"))?.body).toEqual({ note: "CHANGELOG 不对" }));

    fireEvent.click(await screen.findByRole("button", { name: /废\s*弃/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/deprecate"))).toBeTruthy());
  });
});
