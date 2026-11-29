import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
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
    // 灰度规则显示中文摘要，不再显示原始 JSON（UX 改造，变更 iteration-5 #800）
    expect(screen.getByText("环境：prod")).toBeTruthy();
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

  it("JSON 参数用结构化控件编辑；高级 JSON 实时校验，格式不对不能保存", async () => {
    const jsonConfigs = [
      { key: "review.blocked-words", value: '["spam"]', valueType: "JSON", description: "敏感词", sensitive: false, version: 2, updatedBy: "0" },
      { key: "tax.nexus.thresholds", value: '{"defaultSales":"100000","states":{"CA":{"sales":"500000"}}}', valueType: "JSON", description: "阈值", sensitive: false, version: 1, updatedBy: "0" },
    ];
    serve(
      { method: "PUT", path: "/api/admin/v1/system/configs/review.blocked-words", body: { key: "review.blocked-words", version: 3 } },
      { path: "/api/admin/v1/system/feature-flags", body: [] },
      { path: "/api/admin/v1/system/configs", body: jsonConfigs },
    );
    renderPage(<ConfigPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "运行参数" }));
    await screen.findByText("review.blocked-words");
    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("review.blocked-words"))!;
    fireEvent.click(within(row).getByRole("button", { name: /修\s*改/ }));
    const dialog = await lastDialog();
    // 字符串列表用标签输入，不出现 JSON 文本框
    expect(within(dialog).getByText("spam")).toBeTruthy();
    expect(within(dialog).queryByRole("textbox", { name: /^值/ })).toBeNull();
    // 打开高级：格式不对时标红且不提交
    fireEvent.click(within(dialog).getByRole("switch", { name: "高级：编辑 JSON" }));
    fireEvent.change(within(dialog).getByLabelText(/^值/), { target: { value: '["spam",' } });
    expect(await within(dialog).findByText("JSON 格式不正确，请检查括号、引号与逗号")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByText("修改参数 review.blocked-words？")).toBeNull();
    fireEvent.change(within(dialog).getByLabelText(/^值/), { target: { value: '["spam","scam"]' } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(await okButton());
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ value: '["spam","scam"]', version: 2 }));
  });

  it("嵌套 JSON 默认只读预览", async () => {
    serve(
      { path: "/api/admin/v1/system/feature-flags", body: [] },
      {
        path: "/api/admin/v1/system/configs",
        body: [{ key: "tax.nexus.thresholds", value: '{"states":{"CA":{"sales":"500000"}}}', valueType: "JSON", description: "阈值", sensitive: false, version: 1, updatedBy: "0" }],
      },
    );
    renderPage(<ConfigPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "运行参数" }));
    await screen.findByText("tax.nexus.thresholds");
    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("tax.nexus.thresholds"))!;
    fireEvent.click(within(row).getByRole("button", { name: /修\s*改/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/"sales": "500000"/)).toBeTruthy();
    expect(within(dialog).queryByRole("textbox", { name: /^值/ })).toBeNull();
  });

  it("灰度规则用表单填写，提交时组装成 JSON", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/system/feature-flags/payment.reconcile", body: { key: "payment.reconcile", version: 4 } },
      { path: "/api/admin/v1/system/feature-flags", body: flags },
      { path: "/api/admin/v1/system/configs", body: configs },
    );
    renderPage(<ConfigPage />);
    await screen.findByText("payment.reconcile");
    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("payment.reconcile"))!;
    fireEvent.click(within(row).getByRole("button", { name: /改规则/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("放量比例"), { target: { value: "20" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(await okButton());
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: false, rules: '{"percentage":20}', version: 3 }));
  });

  it("灰度规则里的长 ID 原样保留，不丢精度", async () => {
    const big = [{ key: "chat.ai", enabled: true, rules: '{"userIds":[2126491520250556418]}', description: "AI", version: 7, updatedBy: "0" }];
    serve(
      { method: "PUT", path: "/api/admin/v1/system/feature-flags/chat.ai", body: { key: "chat.ai", version: 8 } },
      { path: "/api/admin/v1/system/feature-flags", body: big },
      { path: "/api/admin/v1/system/configs", body: [] },
    );
    renderPage(<ConfigPage />);
    await screen.findByText("chat.ai");
    expect(screen.getByText("指定用户 1 个")).toBeTruthy();
    const row = screen.getAllByRole("row").find((r) => within(r).queryByText("chat.ai"))!;
    fireEvent.click(within(row).getByRole("button", { name: /改规则/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("2126491520250556418")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("放量比例"), { target: { value: "20" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(await okButton());
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ enabled: true, rules: '{"userIds":[2126491520250556418],"percentage":20}', version: 7 }),
    );
  });
});
