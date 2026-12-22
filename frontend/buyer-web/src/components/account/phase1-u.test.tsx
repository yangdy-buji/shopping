import { ApiError } from "@yuanyuan/api-client";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ChallengeProvider, needsChallenge } from "@/components/challenge/challenge";
import { GuestContactForm } from "@/components/cs/guest-contact-form";
import { badgeText, safeLink } from "@/lib/inbox";
import { CloseAccount } from "./close-account";
import { EmailChange, EmailUndo } from "./email-change";
import { InboxBadge } from "./inbox-badge";
import { LoginForm } from "./login-form";
import { MessageCenter } from "./message-center";

/** 一期收尾切片 U（变更 iteration-4 #300–#329）：人机验证、消息中心与角标、改邮箱与撤销、注销、游客联系表单。 */
const router = { replace: vi.fn(), refresh: vi.fn(), push: vi.fn() };
let search = new URLSearchParams();
vi.mock("next/navigation", () => ({
  useRouter: () => router,
  useSearchParams: () => search,
}));

type Route = { method?: string; path: string; status?: number; body?: unknown; times?: number };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  search = new URLSearchParams();
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const idx = routes.findIndex((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const hit = idx >= 0 ? routes[idx] : undefined;
      if (hit?.times !== undefined) {
        hit.times -= 1;
        if (hit.times <= 0) routes.splice(idx, 1);
      }
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
  // Turnstile 桩：渲染即回调令牌（不加载 Cloudflare 脚本）
  window.turnstile = {
    render: (_el: HTMLElement, opts: Record<string, unknown>) => {
      setTimeout(() => (opts.callback as (t: string) => void)("pass-token"), 0);
      return "w1";
    },
    remove: vi.fn(),
  };
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  delete window.turnstile;
});

const challengeError = { code: "RISK_CHALLENGE_REQUIRED", message: "Too many attempts. Please try again later.", details: { challengeProvider: "TURNSTILE" } };

describe("人机验证", () => {
  it("只有启用且后端要求挑战时才需要验证；“稍后再试”形态不渲染", () => {
    const e = new ApiError(429, challengeError);
    expect(needsChallenge(e, "1x00000000000000000000AA")).toBe(true);
    expect(needsChallenge(e, undefined)).toBe(false);
    const later = new ApiError(429, { code: "RISK_CHALLENGE_REQUIRED", message: "x", details: { retryAfterSeconds: 60 } });
    expect(needsChallenge(later, "1x00000000000000000000AA")).toBe(false);
    expect(needsChallenge(new ApiError(429, { code: "PROMO_CODE_CHALLENGE_REQUIRED", message: "x" }), "k")).toBe(true);
    expect(needsChallenge(new Error("x"), "k")).toBe(false);
  });

  it("未启用人机验证时的限频：显示服务端给出的真实等待时间（UAT E22）", async () => {
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      {
        method: "POST",
        path: "/api/buyer/v1/auth/otp/send",
        status: 429,
        body: { code: "RISK_CHALLENGE_REQUIRED", message: "Too many attempts. Please try again in 42 minutes.", details: { retryAfterSeconds: 2501 } },
      },
    );
    render(<LoginForm />);
    fireEvent.change(screen.getByLabelText(/^Email/), { target: { value: "a@example.com" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    expect(await screen.findByText("Too many attempts. Please try again in 42 minutes.")).toBeTruthy();
    expect(screen.queryByTestId("challenge")).toBeNull();
  });

  it("登录发码被要求挑战：完成后带令牌重试", async () => {
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", status: 429, body: challengeError, times: 1 },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "1", cooldownSeconds: 60 } },
    );
    render(
      <ChallengeProvider siteKey="1x00000000000000000000AA">
        <LoginForm />
      </ChallengeProvider>,
    );
    fireEvent.change(screen.getByLabelText(/^Email/), { target: { value: "a@mailinator.com" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    expect(await screen.findByTestId("challenge")).toBeTruthy();
    const button = screen.getByRole("button", { name: "Continue" }) as HTMLButtonElement;
    await waitFor(() => expect(button.disabled).toBe(false));
    fireEvent.click(button);
    expect(await screen.findByLabelText(/^Verification code/)).toBeTruthy();
    const sends = calls.filter((c) => c.path === "/api/buyer/v1/auth/otp/send");
    expect(sends[0].body?.challengeToken).toBeUndefined();
    expect(sends[1].body?.challengeToken).toBe("pass-token");
  });

  it("游客联系表单：挑战后提交，显示参考号", async () => {
    serve(
      { method: "POST", path: "/api/buyer/v1/cs/contact", status: 429, body: challengeError, times: 1 },
      { method: "POST", path: "/api/buyer/v1/cs/contact", body: { caseNo: "CS123", created: true } },
    );
    render(
      <ChallengeProvider siteKey="1x00000000000000000000AA">
        <GuestContactForm />
      </ChallengeProvider>,
    );
    fireEvent.change(screen.getByLabelText(/^Your email/), { target: { value: "g@example.test" } });
    fireEvent.change(screen.getByLabelText(/^Subject/), { target: { value: "Hi" } });
    fireEvent.change(screen.getByLabelText("Message"), { target: { value: "Body" } });
    fireEvent.change(screen.getByLabelText("Topic"), { target: { value: "ACCESSIBILITY" } });
    fireEvent.click(screen.getByRole("button", { name: "Send message" }));
    expect(await screen.findByTestId("challenge")).toBeTruthy();
    const send = screen.getByRole("button", { name: "Send message" }) as HTMLButtonElement;
    await waitFor(() => expect(send.disabled).toBe(false));
    fireEvent.click(send);
    expect((await screen.findByTestId("contact-received")).textContent).toContain("CS123");
    const posts = calls.filter((c) => c.path === "/api/buyer/v1/cs/contact");
    expect(posts[1].body).toMatchObject({ topic: "ACCESSIBILITY", challengeToken: "pass-token", email: "g@example.test" });
    expect(posts[0].body?.requestId).toBe(posts[1].body?.requestId);
  });
});

describe("消息中心", () => {
  it("角标文本与链接白名单", () => {
    expect(badgeText(0)).toBeUndefined();
    expect(badgeText(3)).toBe("3");
    expect(badgeText(120)).toBe("99+");
    expect(safeLink("/orders/S1")).toBe("/orders/S1");
    expect(safeLink("//evil.test")).toBeUndefined();
    expect(safeLink("https://evil.test")).toBeUndefined();
    expect(safeLink("/\t/evil.test")).toBeUndefined();
    expect(safeLink("/\n/evil.test")).toBeUndefined();
    expect(safeLink("/.//evil.test")).toBeUndefined();
  });

  it("顶栏显示未读数", async () => {
    serve({ path: "/api/buyer/v1/inbox/unread-count", body: { unread: 4 } });
    render(<InboxBadge />);
    expect((await screen.findByTestId("inbox-badge")).textContent).toBe("4");
    expect(screen.getByTestId("inbox-link").getAttribute("aria-label")).toBe("Messages, 4 unread");
  });

  it("列出消息、单条已读与全部已读", async () => {
    serve(
      {
        path: "/api/buyer/v1/inbox?",
        body: {
          items: [
            { id: "11", category: "TRANSACTIONAL", title: "Order S1 has shipped", body: "On its way", link: "/orders/S1", read: false, createdAt: "2026-12-01T00:00:00Z" },
            { id: "12", category: "MARKETING", title: "Your coupon expires soon", body: "x", link: "", read: true, createdAt: "2026-11-30T00:00:00Z" },
          ],
          total: 2,
          page: 1,
          size: 20,
        },
      },
      { method: "POST", path: "/api/buyer/v1/inbox/read-all", body: { marked: 1 } },
      { method: "POST", path: "/api/buyer/v1/inbox/read", body: { marked: 1 } },
    );
    render(<MessageCenter />);
    expect(await screen.findByText("Order S1 has shipped")).toBeTruthy();
    expect(screen.getByRole("link", { name: "View details" }).getAttribute("href")).toBe("/orders/S1");
    fireEvent.click(screen.getByRole("button", { name: "Mark as read" }));
    await waitFor(() => expect(calls.some((c) => c.path === "/api/buyer/v1/inbox/read" && (c.body?.ids as string[])[0] === "11")).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "Mark all as read" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/buyer/v1/inbox/read-all")).toBe(true));
  });
});

describe("账号安全", () => {
  it("改邮箱：当前邮箱验证码 → 新邮箱验证码 → 完成", async () => {
    serve(
      { method: "POST", path: "/api/buyer/v1/auth/email-change/start", body: { changeNo: "EC1", challengeId: "7", maskedEmail: "a***@example.test", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/email-change/confirm-current", body: { changeNo: "EC1", challengeId: "8", maskedEmail: "n***@example.test" } },
      { method: "POST", path: "/api/buyer/v1/auth/email-change/confirm-new", body: { userId: "1", displayName: "Ann", newlyRegistered: false } },
    );
    render(<EmailChange />);
    fireEvent.click(screen.getByRole("button", { name: "Send a code to my current email" }));
    fireEvent.change(await screen.findByLabelText("Code from your current email"), { target: { value: "123456" } });
    fireEvent.change(screen.getByLabelText("New email"), { target: { value: "new@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    fireEvent.change(await screen.findByLabelText("Code from your new email"), { target: { value: "654321" } });
    fireEvent.click(screen.getByRole("button", { name: "Change email" }));
    expect((await screen.findByRole("status")).textContent).toContain("Your email has been changed");
    expect(calls.find((c) => c.path.endsWith("/confirm-current"))?.body).toMatchObject({ changeNo: "EC1", challengeId: "7", newEmail: "new@example.test" });
    expect(calls.find((c) => c.path.endsWith("/confirm-new"))?.body).toMatchObject({ challengeId: "8", code: "654321" });
  });

  it("超过 15 分钟未登录：去登录页再回来", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/auth/email-change/start", status: 401, body: { code: "AUTH_REAUTH_REQUIRED", message: "Please sign in again." } });
    render(<EmailChange />);
    fireEvent.click(screen.getByRole("button", { name: "Send a code to my current email" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/login?next=%2Faccount%2Femail&reauth=1"));
  });

  it("撤销链接：成功与失效", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/auth/email-change/undo", body: { reverted: true } });
    render(<EmailUndo token="tok_abcdefghijklmnop" />);
    fireEvent.click(screen.getByRole("button", { name: "Undo the change" }));
    expect((await screen.findByRole("status")).textContent).toContain("restored your previous email");
    cleanup();
    render(<EmailUndo token={null} />);
    expect(screen.getByRole("alert").textContent).toContain("invalid or has expired");
  });

  it("注销：有未完结订单时不能提交", async () => {
    serve({ path: "/api/buyer/v1/account/closure-check", body: { canClose: false, blockers: ["OPEN_ORDERS"], reauthRequired: false } });
    render(<CloseAccount />);
    expect((await screen.findByTestId("closure-blockers")).textContent).toContain("orders that are not finished");
    expect((screen.getByRole("button", { name: "Close my account" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("注销：勾选确认后提交并显示请求号", async () => {
    serve(
      { path: "/api/buyer/v1/account/closure-check", body: { canClose: true, blockers: [], reauthRequired: false } },
      { method: "POST", path: "/api/buyer/v1/account/close", body: { requestNo: "PR-77", status: "IN_PROGRESS" } },
    );
    render(<CloseAccount />);
    const button = (await screen.findByRole("button", { name: "Close my account" })) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    await act(async () => {
      fireEvent.click(screen.getByLabelText("I understand that closing my account is permanent."));
    });
    fireEvent.click(button);
    expect((await screen.findByRole("status")).textContent).toContain("PR-77");
    expect(calls.find((c) => c.path === "/api/buyer/v1/account/close")?.body).toMatchObject({ confirm: true });
  });
});
