import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { HelpPagesPage } from "../cms/HelpPagesPage";
import { GuestReply } from "../cs/CaseDetailPage";
import { feeRules, stateRates, zipRates } from "../settlement/TaxTables";
import { TaxConfigPage } from "../settlement/TaxConfigPage";
import { ConsentConfigPage } from "./ConsentConfigPage";
import { NotificationTemplatesPage } from "./NotificationTemplatesPage";
import { SendLogPage } from "./SendLogPage";

const okButton = async () => {
  const buttons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return buttons[buttons.length - 1];
};

/** 切片 G（变更 iteration-5 #520–#559）后台页面。 */
describe("切片 G 后台页面", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("政策页：单独页签、不能下线、发布可标重大变更", async () => {
    const page = { id: "580106", slug: "accessibility", type: "POLICY", title: "Accessibility Statement", status: "PUBLISHED", version: 4, liveVersionNo: 1, draftVersionNo: 2 };
    serve(
      { method: "POST", path: "/api/admin/v1/cms/pages/580106/publish", body: { page, versions: [] } },
      {
        path: "/api/admin/v1/cms/pages/580106",
        body: { page, versions: [{ versionNo: 2, status: "DRAFT", title: "Accessibility Statement", body: "<p>x</p>" }] },
      },
      { path: "/api/admin/v1/cms/pages", body: [{ id: "1", slug: "track-your-order", type: "HELP", title: "Track", status: "PUBLISHED", version: 0 }, page] },
    );
    renderPage(<HelpPagesPage />);
    expect(await screen.findByText("Track")).toBeTruthy();
    expect(screen.queryByText("/policies/accessibility")).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "政策页" }));
    expect(await screen.findByText("/policies/accessibility")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "编辑 accessibility" }));
    await screen.findByText(/受限 HTML/);
    expect(screen.queryByRole("button", { name: "下线" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "发布草稿" }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("checkbox", { name: /重大变更/ }));
    fireEvent.click(within(dialog).getByRole("button", { name: "确认发布" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/publish"))?.body).toEqual({ version: 4, materialChange: true }));
  });

  it("映射过滤条件：显示代码判定、可编辑过滤，合规必发不可编辑；新建语言版本", async () => {
    const m = { id: "9", eventType: "CaseSlaEscalated", recipientRole: "OPS", templateCode: "CASE_SLA_ESCALATED", channels: ["EMAIL"], conditionExpr: "", filterExpr: "", enabled: true, version: 2 };
    const req = { id: "41", eventType: "DelayNoticeSent", recipientRole: "BUYER", templateCode: "SHIPMENT_DELAYED", channels: ["EMAIL"], conditionExpr: "consentRequired == false", filterExpr: "", enabled: true, version: 1, required: true };
    serve(
      { method: "PUT", path: "/api/admin/v1/notification/mappings/9", body: { ...m, filterExpr: "level == 2" } },
      { path: "/api/admin/v1/notification/mappings", body: [m, req] },
      {
        method: "POST",
        path: "/api/admin/v1/notification/templates/CS_CASE_RECEIVED/EMAIL/locales",
        body: { templateCode: "CS_CASE_RECEIVED", channel: "EMAIL", locale: "es-US", variables: ["caseNo"], versions: [{ version: 1, status: "DRAFT", subject: "s", body: "b" }] },
      },
      { path: "/api/admin/v1/notification/templates/CS_CASE_RECEIVED/EMAIL", body: { templateCode: "CS_CASE_RECEIVED", channel: "EMAIL", locale: "es-US", variables: ["caseNo"], versions: [{ version: 1, status: "DRAFT", subject: "s", body: "b" }] } },
      { path: "/api/admin/v1/notification/templates", body: [{ templateCode: "CS_CASE_RECEIVED", channel: "EMAIL", locale: "en-US", category: "TRANSACTIONAL", activeVersion: 1 }] },
    );
    renderPage(<NotificationTemplatesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "新建语言 CS_CASE_RECEIVED EMAIL" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/语言/), { target: { value: "es-US" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "复制为草稿" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/locales"))?.body).toEqual({ locale: "es-US", sourceLocale: "en-US" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("/templates/CS_CASE_RECEIVED/EMAIL?locale=es-US"))).toBe(true));

    fireEvent.click(screen.getByRole("tab", { name: "事件映射" }));
    expect(await screen.findByText("consentRequired == false")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "过滤条件 SHIPMENT_DELAYED" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "过滤条件 CASE_SLA_ESCALATED" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/条件/), { target: { value: "level == 2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "保 存" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: true, channels: ["EMAIL"], version: 2, filterExpr: "level == 2" }),
    );
  });

  it("发送日志：至少一个条件；结果只显示哈希前缀；分批告知进度", async () => {
    serve(
      {
        path: "/api/admin/v1/notification/send-log",
        body: { total: 1, items: [{ messageNo: "M1", templateCode: "POLICY_UPDATE", templateVersion: 1, templateLocale: "en-US", channel: "EMAIL", recipientType: "BUYER", recipientId: "7", addressHashPrefix: "abcd1234", status: "SUPPRESSED", errorCode: "NOTIFY_CONDITION_NOT_MET", retryCount: 0, eventId: "e" }] },
      },
      { path: "/api/admin/v1/notification/broadcasts", body: [{ id: "1", slug: "privacy", versionNo: 2, status: "RUNNING", sentCount: 40, failedCount: 1 }] },
    );
    renderPage(<SendLogPage />);
    fireEvent.click(await screen.findByRole("button", { name: "查 询" }));
    await screen.findByText(/至少填一个/);
    expect(calls.some((c) => c.path.includes("/send-log"))).toBe(false);
    fireEvent.change(screen.getByLabelText("邮箱"), { target: { value: " a@b.test " } });
    fireEvent.click(screen.getByRole("button", { name: "查 询" }));
    expect(await screen.findByText("abcd1234…")).toBeTruthy();
    expect(screen.getByText("NOTIFY_CONDITION_NOT_MET")).toBeTruthy();
    expect(calls.find((c) => c.path.includes("/send-log?"))?.path).toContain("email=a%40b.test");
    fireEvent.click(screen.getByRole("tab", { name: "分批告知" }));
    expect(await screen.findByText("/policies/privacy v2")).toBeTruthy();
    expect(screen.getByText("发送中")).toBeTruthy();
  });

  it("同意层：保存要确认，带版本与文案", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/privacy/consent-config", body: { bannerEnabled: true, title: "Cookies", body: "B", textVersion: "cookie-v2", version: 1 } },
      { path: "/api/admin/v1/privacy/consent-config", body: { bannerEnabled: true, title: "", body: "", textVersion: "cookie-v1", version: 0 } },
    );
    renderPage(<ConsentConfigPage />);
    expect(await screen.findByText("cookie-v1")).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/标题/), { target: { value: "Cookies" } });
    fireEvent.change(screen.getByLabelText(/正文/), { target: { value: "B" } });
    fireEvent.click(screen.getByRole("button", { name: "保 存" }));
    fireEvent.click(await okButton());
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ bannerEnabled: true, title: "Cookies", body: "B", version: 0 }),
    );
  });

  it("税务表格：JSON 往返不丢精度，空行去掉；邮编前缀按州分组", () => {
    expect(stateRates.parse('{"CA":"7.25","OR":"0"}')).toEqual([
      { state: "CA", rate: "7.25" },
      { state: "OR", rate: "0" },
    ]);
    expect(stateRates.serialize([{ state: " ca ", rate: "7.250" }, { state: "", rate: "1" }])).toBe('{"CA":"7.250"}');
    expect(zipRates.serialize([{ state: "CA", prefix: "900", rate: "9.5" }, { state: "ca", prefix: "9021", rate: "10.25" }])).toBe(
      '{"CA":{"900":"9.5","9021":"10.25"}}',
    );
    expect(zipRates.parse('{"CA":{"900":"9.50"}}')).toEqual([{ state: "CA", prefix: "900", rate: "9.50" }]);
    expect(feeRules.serialize([{ code: "CO_RDF", state: "co", amount: "0.28", scope: "ORDER", minTaxableAmount: "", effectiveFrom: "", effectiveTo: "" }])).toBe(
      '[{"code":"CO_RDF","state":"CO","amount":"0.28","scope":"ORDER"}]',
    );
  });

  it("税务配置：税码映射按类目保存", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/tax/code-mappings/11", body: { categoryId: "11", path: "Home / Lamps", taxCode: "txcd_99999999" } },
      { path: "/api/admin/v1/tax/code-mappings", body: [{ categoryId: "11", path: "Home / Lamps", name: "Lamps", leaf: true, taxCode: null }] },
      { path: "/api/admin/v1/tax/settings", body: { stripeEnabled: false, stripeVersion: 0, settings: [] } },
      { path: "/api/admin/v1/tax/nexus", body: { rows: [] } },
    );
    renderPage(<TaxConfigPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "税码映射" }));
    fireEvent.change(await screen.findByLabelText("税码 Home / Lamps"), { target: { value: "txcd_99999999" } });
    fireEvent.click(screen.getByRole("button", { name: "保 存" }));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ taxCode: "txcd_99999999" }));
  });

  it("回复游客：同一次编辑同一个请求号，发送结果按状态提示", async () => {
    serve({ method: "POST", path: "/api/admin/v1/cs/cases/C1/guest-reply", body: { caseNo: "C1", deliveryStatus: "PENDING" } });
    renderPage(<GuestReply caseNo="C1" />);
    fireEvent.click(await screen.findByRole("button", { name: "回复游客" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("回复内容"), { target: { value: " Hello " } });
    fireEvent.click(within(dialog).getByRole("button", { name: "发 送" }));
    await screen.findByText(/自动重试/);
    const body = calls.find((c) => c.method === "POST")?.body as { requestId: string; content: string };
    expect(body.content).toBe("Hello");
    expect(body.requestId.length).toBeGreaterThanOrEqual(16);
  });
});
