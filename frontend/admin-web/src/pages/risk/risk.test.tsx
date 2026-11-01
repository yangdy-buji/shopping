import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { RiskPage } from "./RiskPage";

const blocks = {
  items: [
    { id: "21", type: "IP", valueDisplay: "203.0.***", reason: "card testing", source: "MANUAL", expired: false, createdAt: "2026-11-20T01:00:00Z" },
    { id: "22", type: "DEVICE", valueDisplay: "device***", reason: "bot", source: "MANUAL", expired: true, expiresAt: "2026-11-01T00:00:00Z", createdAt: "2026-11-01T00:00:00Z" },
  ],
  total: 2,
  page: 1,
  size: 20,
};

const configs = [
  { key: "velocity.SEND_OTP", value: { rules: [{ dim: "IP", window: "1h", challengeAt: 20, blockAt: null }] }, defaultValue: true },
  { key: "velocity.CONFIRM_PAYMENT", value: { rules: [] }, defaultValue: true },
  { key: "velocity.REDEEM_CODE", value: { rules: [{ dim: "CARD", window: "24h", challengeAt: null, blockAt: 5 }] }, defaultValue: false, updatedAt: "2026-11-20T00:00:00Z" },
  { key: "assess.timeout-ms", value: { value: 150 }, defaultValue: true },
];

const decisions = {
  items: [
    { id: "31", scene: "SEND_OTP", actorType: "VISITOR", actorId: "abc", verdict: "CHALLENGE", reasons: ["VELOCITY_IP"], score: 60, ipMasked: "198.51.***", createdAt: "2026-11-20T02:00:00Z" },
    { id: "32", scene: "CONFIRM_PAYMENT", actorType: "BUYER", actorId: "1001", verdict: "BLOCK", reasons: ["BLOCKLIST_CARD"], score: 100, createdAt: "2026-11-20T03:00:00Z" },
  ],
  total: 2,
  page: 1,
  size: 20,
};

const routes = () =>
  serve(
    { method: "POST", path: "/api/admin/v1/risk/blocks/21/remove", status: 204 },
    { method: "POST", path: "/api/admin/v1/risk/blocks", status: 201, body: { id: "23" } },
    { method: "PUT", path: "/api/admin/v1/risk/configs/", status: 204 },
    { path: "/api/admin/v1/risk/blocks", body: blocks },
    { path: "/api/admin/v1/risk/configs", body: configs },
    { path: "/api/admin/v1/risk/decisions", body: decisions },
  );

describe("用户与风控", () => {
  beforeEach(() => {
    calls.length = 0;
    routes();
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("黑名单：列表、加入与移出", async () => {
    renderPage(<RiskPage />);
    expect(await screen.findByText("203.0.***")).toBeTruthy();
    expect(screen.getByText("已到期")).toBeTruthy();
    expect(screen.getByText("长期")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "加入黑名单" }));
    const dialog = await lastDialog();
    await pick("类型", "邮箱域名", dialog);
    fireEvent.change(within(dialog).getByLabelText("值"), { target: { value: "mailinator.com" } });
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "disposable" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /加\s*入/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/risk/blocks")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ type: "EMAIL_DOMAIN", value: "mailinator.com", reason: "disposable" });

    fireEvent.click(screen.getAllByRole("button", { name: /移\s*出/ })[0]);
    const confirms = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
    fireEvent.click(confirms[confirms.length - 1]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/blocks/21/remove"))).toBe(true));
  });

  it("类型筛选按类型重新查询", async () => {
    renderPage(<RiskPage />);
    await screen.findByText("203.0.***");
    await pick("类型筛选", "IP");
    await waitFor(() => expect(calls.some((c) => c.path.includes("type=IP"))).toBe(true));
  });

  it("频率规则：展示默认值并修改", async () => {
    renderPage(<RiskPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "频率规则" }));
    expect(await screen.findByText("IP 每 1 小时 超过 20 次需验证")).toBeTruthy();
    expect(screen.getByText("CARD 每 24 小时 超过 5 次拦截")).toBeTruthy();
    expect(screen.getByText("只查黑名单")).toBeTruthy();
    expect(screen.getByText("已配置")).toBeTruthy();

    fireEvent.click(screen.getAllByRole("button", { name: /修\s*改/ })[0]);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /添加规则/ }));
    const blockInputs = within(dialog).getAllByLabelText("超过次数拦截");
    fireEvent.change(blockInputs[1], { target: { value: "40" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const put = calls.find((c) => c.method === "PUT")!;
    expect(put.path).toBe("/api/admin/v1/risk/configs/velocity.SEND_OTP");
    expect(put.body).toEqual({
      value: {
        rules: [
          { dim: "IP", window: "1h", challengeAt: 20, blockAt: null },
          { dim: "IP", window: "1h", challengeAt: null, blockAt: 40 },
        ],
      },
    });
  });

  it("频率规则：修改超时与删除规则", async () => {
    renderPage(<RiskPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "频率规则" }));
    await screen.findByText("150");
    const edits = screen.getAllByRole("button", { name: /修\s*改/ });
    fireEvent.click(edits[edits.length - 1]);
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("超时毫秒（10–2000）"), { target: { value: "300" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/assess.timeout-ms"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/assess.timeout-ms"))!.body).toEqual({ value: { value: 300 } });

    fireEvent.click(screen.getAllByRole("button", { name: /修\s*改/ })[2]);
    // 关闭动画在 jsdom 中不结束，旧弹窗可能仍在 DOM：按“删除”按钮定位当前弹窗
    const del = await screen.findByRole("button", { name: /删\s*除/ });
    dialog = del.closest(".ant-modal") as HTMLElement;
    fireEvent.click(del);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/velocity.REDEEM_CODE"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/velocity.REDEEM_CODE"))!.body).toEqual({ value: { rules: [] } });
  });

  it("判定记录：展示与筛选", async () => {
    renderPage(<RiskPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "判定记录" }));
    expect(await screen.findByText("VELOCITY_IP")).toBeTruthy();
    expect(screen.getByText("BUYER:1001")).toBeTruthy();
    expect(screen.getAllByText("拦截").length).toBeGreaterThan(0);
    await pick("结论筛选", "拦截");
    await waitFor(() => expect(calls.some((c) => c.path.includes("verdict=BLOCK"))).toBe(true));
    await pick("场景筛选", "付款确认");
    await waitFor(() => expect(calls.some((c) => c.path.includes("scene=CONFIRM_PAYMENT"))).toBe(true));
    fireEvent.change(screen.getByLabelText("主体"), { target: { value: "1001" } });
    fireEvent.keyDown(screen.getByLabelText("主体"), { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.includes("actorId=1001"))).toBe(true));
  });
});
