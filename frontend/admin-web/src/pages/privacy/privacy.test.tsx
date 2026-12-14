import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { filterMenu, MENU } from "../../menu";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { GuestContact } from "../cs/CaseDetailPage";
import { dueTag, retainedText } from "./privacyApi";
import { ConsentsTab, InventoryTab, PrivacyPage, PrivacyRequestPage } from "./PrivacyPage";

/** 隐私与同意（管理后台 #14，privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）。 */
const requests = {
  items: [
    { requestNo: "PR-1", type: "ACCESS", userId: "9", channel: "ACCOUNT", status: "IN_PROGRESS", receivedAt: "2026-11-01T00:00:00Z", dueAt: "2026-12-16T00:00:00Z", daysLeft: 3 },
    { requestNo: "PR-2", type: "DELETE", userId: "8", channel: "ACCOUNT", status: "IN_PROGRESS", receivedAt: "2026-10-01T00:00:00Z", dueAt: "2026-11-15T00:00:00Z", daysLeft: -2 },
  ],
  total: 2,
  page: 1,
  size: 20,
};

const detail = {
  summary: { requestNo: "PR-1", type: "CORRECT", userId: "9", channel: "ACCOUNT", verificationStatus: "VERIFIED", status: "IN_PROGRESS", receivedAt: "2026-11-01T00:00:00Z", dueAt: "2026-12-16T00:00:00Z", daysLeft: 3 },
  legalHold: false,
  tasks: [
    { module: "user", action: "CORRECT", status: "PENDING", attempts: 0 },
    { module: "payment", action: "DELETE", status: "DONE", attempts: 1, retainedReason: "Payment and refund records kept 7 years (tax, accounting, chargebacks); Payment data under a legal hold is kept" },
  ],
};

describe("隐私与同意", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("菜单只对 privacy:handle 可见", () => {
    const keys = (nodes: ReturnType<typeof filterMenu>): string[] => nodes.flatMap((n) => [n.key, ...keys(n.children ?? [])]);
    expect(keys(filterMenu(MENU, new Set(["privacy:handle"])))).toContain("privacy");
    expect(keys(filterMenu(MENU, new Set(["cs:case"])))).not.toContain("privacy");
  });

  it("期限标签：临期橙色、超期红色", () => {
    expect(dueTag(3, true)).toEqual({ text: "剩 3 天", color: "orange" });
    expect(dueTag(20, true).color).toBe("default");
    expect(dueTag(-2, true)).toEqual({ text: "超期 2 天", color: "red" });
    expect(dueTag(5, false).text).toBe("-");
  });

  it("保留说明逐句翻译，未登记的句子原样显示", () => {
    expect(retainedText("Order records kept 7 years for tax and accounting; Something new")).toBe("订单记录按税务与会计要求保留 7 年；Something new");
    expect(retainedText(undefined)).toBe("-");
  });

  it("请求列表：临期与超期标记，链接到详情", async () => {
    serve({ path: "/api/admin/v1/privacy/requests", body: requests });
    renderPage(<PrivacyPage />);
    expect(await screen.findByText("剩 3 天")).toBeTruthy();
    // 渠道走字典（变更 iteration-5 #758）
    expect(screen.getAllByText("账户中心").length).toBe(2);
    expect(screen.queryByText("ACCOUNT")).toBeNull();
    expect(screen.getByText("超期 2 天")).toBeTruthy();
    expect(screen.getByRole("link", { name: "PR-1" }).getAttribute("href")).toBe("/privacy/requests/PR-1");
    expect(calls[0].path).toContain("status=IN_PROGRESS");
  });

  it("详情：标记更正任务完成、延期需填原因", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/privacy/requests/PR-1/tasks/mark", body: detail },
      { method: "POST", path: "/api/admin/v1/privacy/requests/PR-1/extend", body: detail },
      { path: "/api/admin/v1/privacy/requests/PR-1", body: detail },
    );
    renderDetail();
    expect(await screen.findByText("待处理")).toBeTruthy();
    // 模块、动作、身份验证与保留说明走字典（变更 iteration-5 #758）
    expect(screen.getByText("已验证")).toBeTruthy();
    expect(screen.getByText("用户")).toBeTruthy();
    expect(screen.getByText("删除 / 匿名化")).toBeTruthy();
    expect(screen.getByText("支付与退款记录保留 7 年（税务、会计、拒付）；法律保留中的支付数据不删除")).toBeTruthy();
    expect(screen.queryByText("CORRECT")).toBeNull();
    fireEvent.click(screen.getAllByRole("button", { name: "标记结果" })[0]);
    const dialog = await lastDialog();
    // 标记时的说明是内部备注，不进买家通知（变更 iteration-5 #770）
    fireEvent.change(within(dialog).getByLabelText("内部备注（只在后台显示，不会发给买家）"), { target: { value: "Name corrected" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/tasks/mark"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/tasks/mark"))!.body).toEqual({
      module: "user",
      action: "CORRECT",
      status: "DONE",
      note: "Name corrected",
    });

    fireEvent.click(screen.getByRole("button", { name: /延\s*期/ }));
    const ext = await lastDialog();
    fireEvent.change(within(ext).getByLabelText(/原因/), { target: { value: "Need documents" } });
    fireEvent.click(within(ext).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/extend"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/extend"))!.body).toEqual({ days: 45, reason: "Need documents" });
  });

  it("游客工单：填写理由后查看联系方式", async () => {
    serve({
      method: "POST",
      path: "/api/admin/v1/cs/cases/CS9/contact/reveal",
      body: { caseNo: "CS9", email: "guest@example.test", name: "Gus" },
    });
    renderPage(<GuestContact caseNo="CS9" />);
    fireEvent.click(screen.getByRole("button", { name: "查看联系方式" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("查看理由"), { target: { value: "Reply to accessibility feedback" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /查\s*看/ }));
    expect((await screen.findByTestId("guest-contact")).textContent).toContain("guest@example.test");
    expect(calls[0].body).toEqual({ reason: "Reply to accessibility feedback" });
  });

  it("同意记录：用途、状态、来源走字典", async () => {
    serve({
      path: "/api/admin/v1/privacy/consents",
      body: {
        subjectType: "USER",
        subjectId: "9",
        current: [{ purpose: "MARKETING_EMAIL", status: "WITHDRAWN", textVersion: "v1", updatedAt: "2026-11-01T00:00:00Z" }],
        records: [{ purpose: "SALE_SHARING", status: "DENIED", source: "GPC", textVersion: "v1", ipMasked: "1.2.*.*", createdAt: "2026-11-01T00:00:00Z" }],
      },
    });
    renderPage(<ConsentsTab />);
    fireEvent.change(screen.getByLabelText("主体编号"), { target: { value: "9" } });
    fireEvent.keyDown(screen.getByLabelText("主体编号"), { key: "Enter", code: "Enter" });
    expect(await screen.findByText("营销邮件")).toBeTruthy();
    expect(screen.getByText("已撤回")).toBeTruthy();
    expect(screen.getByText("出售 / 共享个人信息")).toBeTruthy();
    expect(screen.getByText("浏览器 GPC 信号")).toBeTruthy();
    expect(screen.queryByText("GPC")).toBeNull();
  });

  it("个人数据清单：模块走字典", async () => {
    serve({
      path: "/api/admin/v1/privacy/inventory",
      body: [{ module: "payment", tableName: "pay_customer", fieldName: "email", category: "CONTACT", sensitive: true, retention: "7 years", deletionMethod: "RETAIN" }],
    });
    renderPage(<InventoryTab />);
    expect(await screen.findByText("支付")).toBeTruthy();
    expect(screen.queryByText("payment")).toBeNull();
  });

  it("代买家提交删除请求（cn-#63）：填买家 id 与原因，带一次性 requestId", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/privacy/requests/delete-on-behalf", body: { summary: { requestNo: "PR-9" }, tasks: [] } },
      { path: "/api/admin/v1/privacy/requests", body: requests },
    );
    renderPage(<PrivacyPage />);
    fireEvent.click(await screen.findByRole("button", { name: "代买家提交删除" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("买家 id"), { target: { value: " 42 " } });
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "监护人来信，孩子 12 岁" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /提\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/delete-on-behalf"))).toBe(true));
    const body = calls.find((c) => c.path.endsWith("/delete-on-behalf"))!.body as { userId: string; requestId: string; reason: string };
    expect(body.userId).toBe("42");
    expect(body.reason).toBe("监护人来信，孩子 12 岁");
    expect(body.requestId).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("法律保留：建立", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/privacy/holds", body: { holdNo: "LH1" } },
      { path: "/api/admin/v1/privacy/holds", body: [{ holdNo: "LH0", scopeType: "USER", scopeId: "9", reason: "Litigation", createdAt: "2026-11-01T00:00:00Z" }] },
      { path: "/api/admin/v1/privacy/requests", body: requests },
    );
    renderPage(<PrivacyPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "法律保留" }));
    expect(await screen.findByText("买家：9")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "建立法律保留" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编号"), { target: { value: "S123" } });
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "Regulator inquiry" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /建\s*立/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/privacy/holds")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ scopeType: "USER", scopeId: "S123", reason: "Regulator inquiry" });
  });
});

function renderDetail() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={["/privacy/requests/PR-1"]}>
          <Routes>
            <Route path="/privacy/requests/:requestNo" element={<PrivacyRequestPage />} />
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}
