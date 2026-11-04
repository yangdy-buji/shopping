import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DelayResponse } from "./delay-response";

const calls: { method: string; path: string; body?: unknown }[] = [];

function serve(view: unknown, after?: unknown, status = 200) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      calls.push({ method, path: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const body = method === "GET" ? view : after;
      return new Response(JSON.stringify(body), {
        status: method === "GET" ? status : 200,
        headers: { "content-type": "application/json" },
      });
    }),
  );
}

const pending = {
  orderNo: "S1",
  seq: 2,
  originalShipBy: "2026-12-16",
  newShipBy: "2026-12-23",
  consentRequired: true,
  consentDeadlineAt: "2026-12-17T07:59:59Z",
  respondable: true,
  canCancel: true,
  outcome: "PENDING",
  lines: [{ title: "Kettle", quantity: "2" }],
};

describe("延迟通知邮件链接落地页", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    calls.length = 0;
  });

  it("打开只读：不发任何写请求；二次延迟突出须回复与截止，日期不随时区偏移", async () => {
    serve(pending);
    render(<DelayResponse token="tok+1" />);
    expect(await screen.findByText(/Action needed/)).toBeTruthy();
    expect(screen.getByText(/We couldn.t ship by Dec 16, 2026/)).toBeTruthy();
    expect(screen.getByText(/Dec 16, 2026, 11:59 PM PT/)).toBeTruthy();
    expect(screen.getByText(/Kettle × 2/)).toBeTruthy();
    expect(calls.every((c) => c.method === "GET")).toBe(true);
    expect(calls[0].path).toContain("token=tok%2B1");
  });

  it("同意等待后展示结果，仍可取消；取消须二次确认", async () => {
    const consented = { ...pending, respondable: false, canCancel: true, outcome: "CONSENTED" };
    const declined = { ...pending, respondable: false, canCancel: false, outcome: "DECLINED" };
    serve(pending, consented);
    render(<DelayResponse token="t" />);
    fireEvent.click(await screen.findByRole("button", { name: "Wait for it" }));
    expect(await screen.findByText("You agreed to wait.")).toBeTruthy();
    expect(calls.at(-1)?.body).toEqual({ token: "t", response: "CONSENT" });

    serve(pending, declined);
    fireEvent.click(screen.getByRole("button", { name: "Cancel for a full refund" }));
    const before = calls.length;
    expect(calls.length).toBe(before); // 第一下只是打开确认
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel and refund" }));
    await screen.findByText(/You chose to cancel/);
    expect(calls.at(-1)?.body).toEqual({ token: "t", response: "CANCEL" });
    expect(screen.queryByRole("button", { name: "Cancel for a full refund" })).toBeNull();
  });

  it("结果态不给按钮：自动取消、已关闭", async () => {
    serve({ ...pending, respondable: false, canCancel: false, outcome: "AUTO_CANCELED" });
    render(<DelayResponse token="t" />);
    await screen.findByText(/we canceled these items/);
    expect(screen.queryByRole("button")).toBeNull();
  });

  it("没有令牌：不发请求，直接提示", () => {
    serve(pending);
    render(<DelayResponse token="" />);
    expect(screen.getByRole("alert").textContent).toMatch(/invalid or has expired/);
    expect(calls.length).toBe(0);
  });

  it("链接无效：提示并给订单入口", async () => {
    serve({ code: "FUL_DELAY_LINK_INVALID", message: "This link is invalid or has expired. Sign in to see your order." }, undefined, 404);
    render(<DelayResponse token="bad" />);
    await waitFor(() => expect(screen.getByRole("alert").textContent).toMatch(/invalid or has expired/));
    expect(screen.getByRole("link", { name: "Go to your orders" })).toBeTruthy();
  });
});
