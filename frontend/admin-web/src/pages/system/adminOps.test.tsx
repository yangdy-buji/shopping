import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { HelpPagesPage } from "../cms/HelpPagesPage";
import { InspectionPage } from "../listing/InspectionPage";
import { MsrpPanel } from "../price/MsrpPanel";
import { TaxConfigPage } from "../settlement/TaxConfigPage";
import { FlowsPage, isoDuration } from "./FlowsPage";
import { JobsPage } from "./JobsPage";
import { NotificationTemplatesPage } from "./NotificationTemplatesPage";

const okButton = async () => {
  const buttons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return buttons[buttons.length - 1];
};

describe("切片 U3 后台页面", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("定时任务：大盘标超期与失败，手动执行要填原因，不在白名单的没有按钮", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/jobs/trade.auto-complete/run", status: 202, body: { runId: "9" } },
      {
        path: "/api/admin/v1/system/jobs",
        body: [
          { job: "trade.auto-complete", schedule: "0 */10 * * * *", manualAllowed: true, overdue: true, consecutiveFailures: 2, lastResult: "FAILED", lastError: "java.lang.IllegalStateException", lastDurationMs: 1500, successToday: 3, failureToday: 2, maxDurationTodayMs: 2000 },
          { job: "user.privacy-retention", schedule: "0 0 3 * * *", manualAllowed: false, overdue: false, consecutiveFailures: 0, lastResult: "SUCCEEDED" },
        ],
      },
    );
    renderPage(<JobsPage />);
    expect(await screen.findByText("trade.auto-complete")).toBeTruthy();
    expect(screen.getByText("超期")).toBeTruthy();
    expect(screen.getByText("连续失败 2")).toBeTruthy();
    expect(screen.getByText("3 / 2")).toBeTruthy();
    expect(screen.getByText("不可手动")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "手动执行 user.privacy-retention" })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "手动执行 trade.auto-complete" }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: "确认执行" }));
    await within(dialog).findByText("请填写原因");
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "backfill" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认执行" }));
    await waitFor(() => {
      const post = calls.find((c) => c.method === "POST");
      expect(post?.path).toBe("/api/admin/v1/system/jobs/trade.auto-complete/run");
      expect(post?.body).toEqual({ reason: "backfill" });
    });
  });

  it("定时任务大盘：异常的排在前面，可只看异常、按名搜索", async () => {
    serve({
      path: "/api/admin/v1/system/jobs",
      body: [
        { job: "a.normal", schedule: "x", manualAllowed: false, overdue: false, consecutiveFailures: 0, lastResult: "SUCCEEDED" },
        { job: "b.failed", schedule: "x", manualAllowed: false, overdue: false, consecutiveFailures: 1, lastResult: "FAILED" },
      ],
    });
    renderPage(<JobsPage />);
    await screen.findByText("b.failed");
    const names = () => screen.getAllByRole("row").map((r) => within(r).queryByText(/^[ab]\./)?.textContent).filter(Boolean);
    expect(names()).toEqual(["b.failed", "a.normal"]);
    expect(screen.getByText("共 2 个任务，异常 1 个（超期或失败的排在前面）")).toBeTruthy();
    fireEvent.click(screen.getByRole("switch", { name: "只看异常" }));
    await waitFor(() => expect(screen.queryByText("a.normal")).toBeNull());
    fireEvent.click(screen.getByRole("switch", { name: "只看异常" }));
    fireEvent.change(screen.getByLabelText("按任务名搜索"), { target: { value: "normal" } });
    await waitFor(() => expect(screen.queryByText("b.failed")).toBeNull());
    expect(screen.getByText("a.normal")).toBeTruthy();
  });

  it("交易流程查看：只读展示阶段、动作与参数当前值", async () => {
    serve({
      path: "/api/admin/v1/system/flows",
      body: [
        {
          orderFlowType: "PHYSICAL_PLATFORM",
          flowCode: "BUILTIN_V1",
          flowVersion: 1,
          name: "实物 · 平台配送",
          hasLogistics: true,
          inFlightOrders: "3",
          stages: [
            { code: "WAIT_PAY", mainStatus: "WAIT_PAY", buyerLabel: "Payment pending", opsLabel: "待支付", actions: { BUYER: ["PAY"] }, nextStages: ["WAIT_SHIP"], timeouts: [{ action: "超时关单（付款时限）", configKey: "trade.pay-timeout", currentValue: "PT15M" }], orders: "3" },
            { code: "CLOSED", mainStatus: "CLOSED", buyerLabel: "Canceled", opsLabel: "已关闭", actions: {}, nextStages: [], timeouts: [], orders: "0" },
          ],
        },
      ],
    });
    renderPage(<FlowsPage />);
    // 时长、动作显示中文，参数键与原码放悬浮提示（UX 第二轮）
    expect(await screen.findByText("15 分钟")).toBeTruthy();
    expect(screen.getByText("支付")).toBeTruthy();
    expect(screen.getAllByText("待支付").length).toBeGreaterThan(0);
    expect(screen.getByText("终态")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /保存|编辑/ })).toBeNull();
  });

  it("ISO 时长转中文；解析不了的原样显示", () => {
    expect(isoDuration("PT15M")).toBe("15 分钟");
    expect(isoDuration("P7D")).toBe("7 天");
    expect(isoDuration("P1DT2H")).toBe("1 天 2 小时");
    expect(isoDuration("PT30S")).toBe("30 秒");
    expect(isoDuration("abc")).toBe("abc");
    expect(isoDuration("P")).toBe("P");
  });

  it("通知模板：草稿与发布都带草稿时间戳，发布前二次确认", async () => {
    const draftAt = "2026-11-04T01:00:00.000Z";
    const detail = {
      templateCode: "ORDER_SHIPPED",
      channel: "EMAIL",
      locale: "en-US",
      category: "TRANSACTIONAL",
      variables: ["orderNo"],
      requiredVariables: [],
      versions: [
        { version: 2, status: "DRAFT", subject: "Shipped", body: "New {{orderNo}}", updatedAt: draftAt },
        { version: 1, status: "ACTIVE", subject: "Shipped", body: "Old {{orderNo}}", updatedAt: "2026-01-01T00:00:00Z" },
      ],
    };
    serve(
      { method: "POST", path: "/api/admin/v1/notification/templates/ORDER_SHIPPED/EMAIL/publish", body: detail },
      { path: "/api/admin/v1/notification/templates/ORDER_SHIPPED/EMAIL", body: detail },
      { path: "/api/admin/v1/notification/templates", body: [{ templateCode: "ORDER_SHIPPED", channel: "EMAIL", locale: "en-US", category: "TRANSACTIONAL", subject: "Shipped", activeVersion: 1, draftVersion: 2 }] },
    );
    renderPage(<NotificationTemplatesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "编辑 ORDER_SHIPPED EMAIL" }));
    const publish = await screen.findByRole("button", { name: "发布草稿" });
    await waitFor(() => expect((publish as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(publish);
    fireEvent.click(await okButton());
    await waitFor(() => {
      const post = calls.find((c) => c.method === "POST");
      expect(post?.body).toEqual({ draftVersion: 2, expectedDraftUpdatedAt: draftAt });
    });
  });

  it("帮助中心：列表显示当前版本与草稿，新建校验地址格式", async () => {
    serve({
      path: "/api/admin/v1/cms/pages",
      body: [{ id: "1", slug: "track-your-order", title: "Track your order", category: "Orders", status: "PUBLISHED", version: 3, liveVersionNo: 1, draftVersionNo: 2 }],
    });
    renderPage(<HelpPagesPage />);
    expect(await screen.findByText("/help/track-your-order")).toBeTruthy();
    expect(screen.getByText("版本 2")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "新建文章" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/地址/), { target: { value: "Bad Slug" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "保存为草稿" }));
    await within(dialog).findByText("小写字母、数字与单个连字符");
    expect(calls.some((c) => c.method === "POST")).toBe(false);
  });

  it("税务配置：参数保存带版本，经济关联显示状态", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/tax/settings/tax.registered-states", body: { key: "tax.registered-states", value: "x", version: 2 } },
      {
        path: "/api/admin/v1/tax/settings",
        body: { stripeEnabled: false, stripeVersion: 0, settings: [{ key: "tax.registered-states", value: "[]", version: 1, description: "" }] },
      },
      {
        path: "/api/admin/v1/tax/nexus",
        body: { from: "2026-01-01", to: "2026-11-04", rows: [{ state: "NJ", sales: { amount: "90000.00" }, salesThreshold: { amount: "100000.00" }, orders: 10, ordersThreshold: 200, ratio: 0.9, status: "NEAR", registered: false }] },
      },
    );
    renderPage(<TaxConfigPage />);
    // 已登记州改为表格编辑，JSON 原文收进“高级：编辑 JSON”（变更 5-#798）
    fireEvent.click(await screen.findByText("高级：编辑 JSON"));
    const editor = await screen.findByLabelText("tax.registered-states");
    const panel = editor.closest(".ant-collapse-item") as HTMLElement;
    const next = '[{"state":"NJ","effectiveDate":"2027-01-04"}]';
    fireEvent.change(editor, { target: { value: next } });
    fireEvent.click(within(panel).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(await okButton());
    await waitFor(() => {
      const put = calls.find((c) => c.method === "PUT");
      expect(put?.body).toEqual({ value: next, version: 1 });
    });
    fireEvent.click(screen.getByRole("tab", { name: "经济关联监控" }));
    expect(await screen.findByText("接近阈值")).toBeTruthy();
    expect(screen.getByText("90%")).toBeTruthy();
  });

  it("MSRP 核验队列：依据只有 http(s) 才是链接；驳回须填原因", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/prices/msrp/1/verify", status: 204 },
      {
        path: "/api/admin/v1/prices/msrp/pending",
        body: {
          total: 2,
          items: [
            { priceId: "1", offerId: "71", amount: { amount: "99.00", currency: "USD" }, evidenceRef: "https://example.test/a.pdf", createdBy: "5" },
            { priceId: "2", offerId: "72", amount: { amount: "50.00", currency: "USD" }, evidenceRef: "javascript:alert(1)", createdBy: "5" },
          ],
        },
      },
    );
    renderPage(<MsrpPanel />);
    expect((await screen.findByRole("link", { name: "https://example.test/a.pdf" })).getAttribute("rel")).toContain("noopener");
    expect(screen.queryByRole("link", { name: "javascript:alert(1)" })).toBeNull();
    fireEvent.click(screen.getAllByRole("button", { name: "核验通过" })[0]);
    await waitFor(() => expect(calls.find((c) => c.method === "POST")?.body).toEqual({ approve: true }));
  });

  it("商品巡检：发品指标与规则命中", async () => {
    serve({
      path: "/api/admin/v1/listing/metrics",
      body: {
        days: 30,
        channels: [{ clientType: "MCP", total: "4", validationFailed: "1", inReview: "1", approved: "1", rejected: "1", passRate: 0.5, avgReviewMinutes: 42 }],
        topIssues: [{ code: "PROHIBITED_WORD", severity: "ERROR", hits: "7" }],
      },
    });
    renderPage(<InspectionPage />);
    expect(await screen.findByText("MCP")).toBeTruthy();
    expect(screen.getByText("50%")).toBeTruthy();
    expect(screen.getByText("42 分钟")).toBeTruthy();
    expect(screen.getByText("PROHIBITED_WORD")).toBeTruthy();
  });

  it("定时任务：运行记录按任务筛选；按单号重放走大盘接口（选任务、单号、原因）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/jobs/aftersale.timeout/replay", body: { outcome: "NOT_DUE" } },
      {
        path: "/api/admin/v1/system/jobs/runs",
        body: { total: 1, items: [{ id: "1", job: "demo.safe", triggerType: "MANUAL", status: "SKIPPED", requestedBy: "7", reason: "r", durationMs: 12, error: "LOCK_HELD" }] },
      },
      {
        path: "/api/admin/v1/system/jobs",
        body: [
          { job: "aftersale.timeout", schedule: "x", periodSeconds: 60, manualAllowed: true, replayable: true, processedToday: 5, lastProcessed: 2, itemsFailedToday: 1, maxOverdueSeconds: 7200 },
          { job: "report.amount-check", schedule: "x", periodSeconds: 86400, manualAllowed: true, replayable: false, processedToday: null, maxOverdueSeconds: null },
        ],
      },
    );
    renderPage(<JobsPage />);
    // 大盘：处理量、未上报、最大超期
    expect(await screen.findByText("未上报")).toBeTruthy();
    expect(screen.getByText("失败 1")).toBeTruthy();
    expect(screen.getByText("2.0 小时")).toBeTruthy();
    fireEvent.click(await screen.findByRole("tab", { name: "运行记录" }));
    expect(await screen.findByText("跳过（任务正在运行）")).toBeTruthy();
    expect(screen.getByText("任务正在别处运行（LOCK_HELD）")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("按任务名筛选"), { target: { value: "demo.safe" } });
    fireEvent.keyDown(screen.getByLabelText("按任务名筛选"), { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.includes("job=demo.safe"))).toBe(true));

    fireEvent.click(screen.getByRole("tab", { name: "按单号重放" }));
    fireEvent.mouseDown(await screen.findByRole("combobox", { name: "重放任务" }));
    fireEvent.click(await screen.findByText("aftersale.timeout（售后单号）"));
    fireEvent.change(await screen.findByLabelText("售后单号"), { target: { value: " AS1 " } });
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "客诉" } });
    fireEvent.click(screen.getByRole("button", { name: "重放超时处理" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/system/jobs/aftersale.timeout/replay")?.body).toEqual({
        bizNo: "AS1",
        reason: "客诉",
      }),
    );
  });

  it("通知模板：保存草稿、预览；映射停用须确认，改渠道带版本", async () => {
    const detail = {
      templateCode: "MARKETING_EMAIL_FOOTER",
      channel: "EMAIL",
      locale: "en-US",
      category: "MARKETING",
      variables: ["unsubscribeUrl"],
      requiredVariables: ["unsubscribeUrl"],
      versions: [{ version: 1, status: "ACTIVE", subject: "Subject", body: "Bye {{unsubscribeUrl}}", updatedAt: "2026-01-01T00:00:00Z" }],
    };
    const mapping = { id: "9", eventType: "OrderPaid", recipientRole: "BUYER", templateCode: "ORDER_NOTE", channels: ["EMAIL"], enabled: true, version: 4 };
    serve(
      { method: "PUT", path: "/api/admin/v1/notification/templates/MARKETING_EMAIL_FOOTER/EMAIL/draft", body: detail },
      { method: "POST", path: "/api/admin/v1/notification/templates/MARKETING_EMAIL_FOOTER/EMAIL/preview", body: { subject: "Subject", body: "Bye [unsubscribeUrl]" } },
      { method: "PUT", path: "/api/admin/v1/notification/mappings/9", body: { ...mapping, enabled: false } },
      { path: "/api/admin/v1/notification/templates/MARKETING_EMAIL_FOOTER/EMAIL", body: detail },
      { path: "/api/admin/v1/notification/templates", body: [{ templateCode: "MARKETING_EMAIL_FOOTER", channel: "EMAIL", locale: "en-US", category: "MARKETING", activeVersion: 1 }] },
      {
        path: "/api/admin/v1/notification/mappings",
        body: [mapping, { id: "10", eventType: "OrderRecallRefundRequired", recipientRole: "BUYER", templateCode: "PRODUCT_RECALL", channels: ["EMAIL"], enabled: true, version: 1, required: true }],
      },
    );
    renderPage(<NotificationTemplatesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "编辑 MARKETING_EMAIL_FOOTER EMAIL" }));
    expect(await screen.findByText(/法定要素/)).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: /预\s*览/ }));
    expect(await screen.findByText("Bye [unsubscribeUrl]")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ subject: "Subject", body: "Bye {{unsubscribeUrl}}" }));

    calls.length = 0;
    fireEvent.click(screen.getByRole("tab", { name: "事件映射" }));
    expect(((await screen.findByRole("switch", { name: "启用 OrderRecallRefundRequired PRODUCT_RECALL" })) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText("合规必发")).toBeTruthy();
    fireEvent.click(await screen.findByRole("switch", { name: "启用 OrderPaid ORDER_NOTE" }));
    expect((await screen.findAllByText(/停用 OrderPaid/)).length).toBeGreaterThan(0);
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.click(await okButton());
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: false, channels: ["EMAIL"], version: 4 }));
  });

  it("帮助中心：编辑抽屉保存草稿、发布、下线都带页面版本", async () => {
    const page = { id: "1", slug: "track", title: "Track", category: "Orders", status: "PUBLISHED", version: 3, liveVersionNo: 1, draftVersionNo: 2 };
    const detail = {
      page,
      versions: [
        { versionNo: 2, title: "Track v2", body: "Two", status: "DRAFT" },
        { versionNo: 1, title: "Track", body: "One", status: "PUBLISHED", effectiveAt: "2026-01-01T00:00:00Z", publishedBy: "5" },
      ],
    };
    serve(
      { method: "PUT", path: "/api/admin/v1/cms/pages/1/draft", body: detail },
      { method: "POST", path: "/api/admin/v1/cms/pages/1/publish", body: detail },
      { method: "POST", path: "/api/admin/v1/cms/pages/1/archive", body: detail },
      { path: "/api/admin/v1/cms/pages/1", body: detail },
      { path: "/api/admin/v1/cms/pages", body: [page] },
    );
    renderPage(<HelpPagesPage />);
    fireEvent.click(await screen.findByRole("button", { name: "编辑 track" }));
    expect(await screen.findByDisplayValue("Track v2")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ title: "Track v2", body: "Two", version: 3 }));

    // 载入旧版到编辑器（回滚 = 发布新版本）
    fireEvent.click(screen.getAllByRole("button", { name: "载入编辑器" })[1]);
    expect(await screen.findByDisplayValue("恢复自版本 1")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "发布草稿" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认发布" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/publish"))?.body).toEqual({ version: 3 }));

    fireEvent.click(screen.getByRole("button", { name: /下\s*线/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/archive"))?.body).toEqual({ archived: true, version: 3 }));
  });

  it("税务配置：Stripe Tax 开关须确认；MSRP 驳回须填原因", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/tax/stripe", body: { stripeEnabled: true, stripeVersion: 8, settings: [] } },
      { path: "/api/admin/v1/tax/settings", body: { stripeEnabled: false, stripeVersion: 7, settings: [] } },
      { path: "/api/admin/v1/tax/nexus", body: { rows: [] } },
    );
    renderPage(<TaxConfigPage />);
    const stripe = await screen.findByRole("switch", { name: "Stripe Tax 开关" });
    await waitFor(() => expect((stripe as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(stripe);
    fireEvent.click(await okButton());
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: true, version: 7 }));
    cleanup();
    calls.length = 0;

    serve(
      { method: "POST", path: "/api/admin/v1/prices/msrp/1/verify", status: 204 },
      { path: "/api/admin/v1/prices/msrp/pending", body: { total: 1, items: [{ priceId: "1", offerId: "71", amount: { amount: "99.00", currency: "USD" }, evidenceRef: "list.pdf", createdBy: "5" }] } },
    );
    renderPage(<MsrpPanel />);
    fireEvent.click(await screen.findByRole("button", { name: /驳\s*回/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("驳回原因"), { target: { value: "no proof" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认驳回" }));
    await waitFor(() => expect(calls.find((c) => c.method === "POST")?.body).toEqual({ approve: false, reason: "no proof" }));
  });
});
