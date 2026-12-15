import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NotificationPreferences } from "./notification-preferences";
import { Unsubscribe } from "./unsubscribe";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";

/** 迭代 6 切片 6B（变更 iteration-5 #156）：偏好中心与退订落地页。 */
type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

const items = (marketing: boolean) => ({
  items: [
    { key: "MARKETING_EMAIL", channel: "EMAIL", optedIn: marketing, available: true },
    { key: "MARKETING_SMS", channel: "SMS", optedIn: false, available: false },
    { key: "MARKETING_INBOX", channel: "INBOX", optedIn: true, available: true },
    { key: "REVIEW_INVITATION_EMAIL", channel: "EMAIL", optedIn: true, available: true },
    { key: "TRANSACTIONAL_SMS", channel: "SMS", optedIn: true, available: false },
  ],
});

beforeEach(() => {
  routes = [];
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit?.status ?? (hit ? 200 : 404),
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("偏好中心", () => {
  const BASE = "/api/buyer/v1/account/notification-preferences";

  it("显示当前状态，修改后保存；短信项与必发邮件没有开关", async () => {
    routes = [
      { path: BASE, body: items(false) },
      { method: "PUT", path: `${BASE}/MARKETING_EMAIL`, body: items(true) },
    ];
    render(<NotificationPreferences />);
    const marketing = (await screen.findByRole("checkbox", { name: /Deals and reminders/ })) as HTMLInputElement;
    expect(marketing.checked).toBe(false);
    expect((screen.getByRole("checkbox", { name: /Review requests/ }) as HTMLInputElement).checked).toBe(true);
    expect(screen.getAllByRole("checkbox")).toHaveLength(4);
    expect(screen.getByText(/can't be turned off/)).toBeTruthy();

    fireEvent.click(marketing);
    expect(await screen.findByText("Your preferences have been saved.")).toBeTruthy();
    const put = calls.find((c) => c.method === "PUT");
    expect(put?.path).toBe(`${BASE}/MARKETING_EMAIL`);
    expect(put?.body).toEqual({ optedIn: true });
    expect(((await screen.findByRole("checkbox", { name: /Deals and reminders/ })) as HTMLInputElement).checked).toBe(true);
  });

  it("保存失败：提示且不改变状态", async () => {
    routes = [
      { path: BASE, body: items(false) },
      { method: "PUT", path: `${BASE}/MARKETING_EMAIL`, status: 400, body: { code: "X", message: "Nope" } },
    ];
    render(<NotificationPreferences />);
    fireEvent.click(await screen.findByRole("checkbox", { name: /Deals and reminders/ }));
    expect(await screen.findByText("Nope")).toBeTruthy();
    expect((screen.getByRole("checkbox", { name: /Deals and reminders/ }) as HTMLInputElement).checked).toBe(false);
  });
});

describe("中国站消息设置（cn-trial 复测 #26）", () => {
  it("只有站内信提醒一个开关，必发说明讲短信与站内信", async () => {
    routes = [{ path: "/api/buyer/v1/account/notification-preferences", body: items(false) }];
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY" }}>
        <NotificationPreferences />
      </SiteParamsProvider>,
    );
    expect(await screen.findByRole("heading", { name: "Message settings" })).toBeTruthy();
    expect(screen.getAllByRole("checkbox")).toHaveLength(1);
    expect(screen.queryByRole("checkbox", { name: /Deals and reminders/ })).toBeNull();
    expect(screen.getByText("Order and account messages")).toBeTruthy();
  });
});

describe("退订落地页", () => {
  const BASE = "/api/buyer/v1/notifications/unsubscribe";

  it("打开页面不提交；确认后才退订", async () => {
    routes = [
      { path: BASE, body: { topic: "MARKETING_EMAIL" } },
      { method: "POST", path: BASE, body: { topic: "MARKETING_EMAIL" } },
    ];
    render(<Unsubscribe token="7.m.abc" />);
    const button = await screen.findByRole("button", { name: "Unsubscribe" });
    expect(screen.getByText(/deals and reminder emails/)).toBeTruthy();
    expect(calls.filter((c) => c.method === "POST")).toHaveLength(0);
    fireEvent.click(button);
    expect(await screen.findByText("You're unsubscribed")).toBeTruthy();
    await waitFor(() => expect(calls.filter((c) => c.method === "POST")).toHaveLength(1));
    expect(calls.find((c) => c.method === "POST")?.path).toBe(`${BASE}?token=7.m.abc`);
  });

  it("无效令牌：引导到偏好中心，没有退订按钮", async () => {
    routes = [{ path: BASE, status: 400, body: { code: "NOTIFY_UNSUBSCRIBE_LINK_INVALID", message: "x" } }];
    render(<Unsubscribe token="bad" />);
    expect(await screen.findByText("This link isn't valid")).toBeTruthy();
    expect(screen.queryByRole("button")).toBeNull();
  });

  it("没有令牌：不发请求", () => {
    render(<Unsubscribe token="" />);
    expect(screen.getByText("This link isn't valid")).toBeTruthy();
    expect(calls).toHaveLength(0);
  });
});
