import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { TrendSourcesPage } from "./TrendSourcesPage";

const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Ops", permissions } });

const manual = {
  code: "manual",
  name: "Operator import",
  platformDefault: true,
  installed: true,
  enabled: true,
  capabilities: ["IMPORT"],
  metricTypes: ["MENTION"],
  compliance: "OPERATOR_IMPORT",
  schedulable: false,
  dataRetentionDays: 365,
  attributionRequired: false,
  weight: 1.0,
  settings: {},
  contractNo: null,
  contractExpiresAt: null,
  contractExpiringSoon: false,
  complianceConfirmedBy: 2,
  complianceConfirmedAt: "2026-11-18T10:00:00Z",
  lastRunAt: null,
  lastStatus: null,
  lastError: null,
  version: 3,
};

const youtube = {
  code: "youtube",
  name: "YouTube Data API",
  platformDefault: false,
  installed: true,
  enabled: false,
  capabilities: ["DISCOVER", "VERIFY"],
  metricTypes: ["VIEWS"],
  compliance: "OFFICIAL_API",
  schedulable: false,
  dataRetentionDays: 30,
  attributionRequired: true,
  weight: 1.5,
  settings: { region: "US" },
  contractNo: null,
  contractExpiresAt: null,
  contractExpiringSoon: false,
  complianceConfirmedBy: null,
  complianceConfirmedAt: null,
  lastRunAt: "2026-11-18T09:00:00Z",
  lastStatus: "FAILED",
  lastError: "QUOTA_EXCEEDED",
  version: 7,
};

const runs = [
  {
    bizDate: "2026-11-18",
    sourceCode: "youtube",
    phase: "DISCOVER",
    status: "FAILED",
    signalCount: 0,
    errorKind: "QUOTA_EXCEEDED",
    attempts: 3,
    startedAt: "2026-11-18T09:00:00Z",
    finishedAt: "2026-11-18T09:05:00Z",
  },
  {
    bizDate: "2026-11-18",
    sourceCode: "internal",
    phase: "DISCOVER",
    status: "SUCCEEDED",
    signalCount: 12,
    errorKind: null,
    attempts: 1,
    startedAt: "2026-11-18T09:00:00Z",
    finishedAt: "2026-11-18T09:01:00Z",
  },
];

const signals = [
  {
    id: 11,
    sourceCode: "manual",
    bizDate: "2026-11-18",
    kind: "KEYWORD",
    subject: "standing desk",
    metricType: "MENTION",
    rawValue: 1,
    evidenceUrls: ["https://example.com/a", "javascript:alert(1)"],
    observedAt: "2026-11-18T08:00:00Z",
  },
];

const routes = (enabled: boolean, permissions = ["selection:read", "selection:manage"]) => [
  session(permissions),
  { method: "PUT", path: "/api/admin/v1/selection/sources/youtube", body: { ...youtube, enabled: true, version: 8 } },
  { method: "POST", path: "/api/admin/v1/selection/signals/import", body: { received: 4, imported: 2, duplicates: 1, rejected: 1 } },
  { path: "/api/admin/v1/selection/sources", body: { enabled, sources: [manual, youtube] } },
  { path: "/api/admin/v1/selection/runs", body: runs },
  { path: "/api/admin/v1/selection/signals", body: signals },
];

describe("热度来源", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出两条来源、采集记录与信号；人工来源不参与定时采集，证据只放行 https", async () => {
    serve(...routes(true));
    renderPage(<TrendSourcesPage />);
    const yt = (await screen.findByText("YouTube Data API")).closest("tr")!;
    expect(within(yt).getByText("接入包")).toBeTruthy();
    expect(within(yt).getByText("官方接口")).toBeTruthy();
    expect(within(yt).getByText("QUOTA_EXCEEDED")).toBeTruthy();
    const man = screen.getByText("Operator import").closest("tr")!;
    expect(within(man).getByText("平台默认")).toBeTruthy();
    expect(within(man).getByText("人工导入")).toBeTruthy();
    expect(within(man).getByText("不参与定时采集")).toBeTruthy();
    expect(screen.queryByText("智能选品未开启（开关 selection.enabled），本页只读")).toBeNull();
    // 采集记录
    expect(await screen.findByText("成功")).toBeTruthy();
    // 信号：https 链接新窗口打开，非 https 不显示
    const link = (await screen.findByText("https://example.com/a")).closest("a")!;
    expect(link.getAttribute("target")).toBe("_blank");
    expect(screen.queryByText("javascript:alert(1)")).toBeNull();
    await waitFor(() => expect(screen.getByRole("switch", { name: "启用 youtube" }).hasAttribute("disabled")).toBe(false));
  });

  it("总开关关闭时显示只读提示，启停、权重与导入都禁用", async () => {
    serve(...routes(false));
    renderPage(<TrendSourcesPage />);
    expect(await screen.findByText("智能选品未开启（开关 selection.enabled），本页只读")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.getByRole("switch", { name: "启用 youtube" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("switch", { name: "启用 manual" }).hasAttribute("disabled")).toBe(true);
    expect((screen.getByLabelText("权重 youtube") as HTMLInputElement).disabled).toBe(true);
    expect(screen.getByRole("button", { name: "导入线索" }).hasAttribute("disabled")).toBe(true);
  });

  it("只有 selection:read 时不显示导入按钮、开关禁用", async () => {
    serve(...routes(true, ["selection:read"]));
    renderPage(<TrendSourcesPage />);
    await screen.findByText("YouTube Data API");
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByRole("button", { name: "导入线索" })).toBeNull();
    expect(screen.getByRole("switch", { name: "启用 youtube" }).hasAttribute("disabled")).toBe(true);
  });

  it("启用来源须勾选合规确认后才提交 PUT（带 version 与 complianceConfirmed）", async () => {
    serve(...routes(true));
    renderPage(<TrendSourcesPage />);
    await screen.findByText("YouTube Data API");
    const sw = screen.getByRole("switch", { name: "启用 youtube" });
    await waitFor(() => expect(sw.hasAttribute("disabled")).toBe(false));
    fireEvent.click(sw);
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: /启\s*用/ });
    expect(ok.hasAttribute("disabled")).toBe(true);
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.click(within(dialog).getByRole("checkbox"));
    await waitFor(() => expect(ok.hasAttribute("disabled")).toBe(false));
    fireEvent.click(ok);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path === "/api/admin/v1/selection/sources/youtube")?.body).toMatchObject({
        version: 7,
        enabled: true,
        complianceConfirmed: true,
        weight: 1.5,
      }),
    );
  });

  it("停用直接提交，带回当前版本", async () => {
    serve(session(["*"]), { method: "PUT", path: "/api/admin/v1/selection/sources/manual", body: { ...manual, enabled: false, version: 4 } }, ...routes(true).slice(1));
    renderPage(<TrendSourcesPage />);
    await screen.findByText("Operator import");
    const sw = screen.getByRole("switch", { name: "启用 manual" });
    await waitFor(() => expect(sw.hasAttribute("disabled")).toBe(false));
    fireEvent.click(sw);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path === "/api/admin/v1/selection/sources/manual")?.body).toMatchObject({
        version: 3,
        enabled: false,
      }),
    );
  });

  it("逐行填写导入：前端组装 rows 提交，链接须 https", async () => {
    serve(...routes(true));
    renderPage(<TrendSourcesPage />);
    await screen.findByText("YouTube Data API");
    const open = screen.getByRole("button", { name: "导入线索" });
    await waitFor(() => expect(open.hasAttribute("disabled")).toBe(false));
    fireEvent.click(open);
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("关键词 1"), { target: { value: " standing desk " } });
    fireEvent.change(within(dialog).getByLabelText("链接 1"), { target: { value: "http://example.com/a" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "+ 添加一行" }));
    fireEvent.change(await within(dialog).findByLabelText("关键词 2"), { target: { value: "lamp" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /导\s*入/ }));
    expect(await within(dialog).findByText("链接须以 https:// 开头")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.change(within(dialog).getByLabelText("链接 1"), { target: { value: "https://example.com/a" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /导\s*入/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/selection/signals/import")?.body).toEqual({
        rows: [
          { keyword: "standing desk", link: "https://example.com/a", note: null },
          { keyword: "lamp", link: null, note: null },
        ],
      }),
    );
    expect(await screen.findByText("新增 2 条，重复 1 条，丢弃 1 条")).toBeTruthy();
  });

  it("CSV 导入调用 POST 并显示结果", async () => {
    serve(...routes(true));
    renderPage(<TrendSourcesPage />);
    await screen.findByText("YouTube Data API");
    const open = screen.getByRole("button", { name: "导入线索" });
    await waitFor(() => expect(open.hasAttribute("disabled")).toBe(false));
    fireEvent.click(open);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByText("粘贴 CSV"));
    const csv = "keyword,link,note\nstanding desk,https://example.com/a,\nlamp,,";
    fireEvent.change(await within(dialog).findByLabelText("线索 CSV"), { target: { value: csv } });
    const btn = within(dialog).getByRole("button", { name: /导\s*入/ });
    await waitFor(() => expect(btn.hasAttribute("disabled")).toBe(false));
    fireEvent.click(btn);
    await waitFor(() => expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/selection/signals/import")?.body).toEqual({ csv }));
    expect(await screen.findByText("新增 2 条，重复 1 条，丢弃 1 条")).toBeTruthy();
  });
});
