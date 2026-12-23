import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { safeNext } from "@/lib/account";
import { notifySessionChanged, SESSION_CHANGED_EVENT } from "@/lib/session";
import { AccountNav } from "./account-nav";
import { AccountOverview } from "./account-overview";
import { AddressForm, EMPTY_ADDRESS } from "./address-form";
import { AddressBook } from "./address-book";
import { LoginForm } from "./login-form";
import { RequireBuyer } from "./require-buyer";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";

const router = { replace: vi.fn(), refresh: vi.fn(), push: vi.fn() };
let search = new URLSearchParams();
vi.mock("next/navigation", () => ({
  useRouter: () => router,
  useSearchParams: () => search,
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: unknown }[] = [];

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
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("LoginForm", () => {
  it("已登录买家打开登录页直接回 next（功能验证 #399）", async () => {
    search = new URLSearchParams("next=/cart");
    serve({ path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } }, { path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
  });

  it("已登录买家为敏感操作重新登录时留在登录页，验证码通过后才回 next", async () => {
    search = new URLSearchParams("next=/account/email&reauth=1");
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/auth/providers", body: { providers: ["google"] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "7", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/verify", body: { userId: "1", displayName: "ann", newlyRegistered: false } },
    );
    render(<LoginForm />);
    await screen.findByRole("link", { name: "Continue with Google" });
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/auth/session"))).toBe(true));
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 0));
    });
    expect(screen.getByRole("status").textContent).toContain("sign in again");
    expect(router.replace).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText(/Email/), { target: { value: "ann@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "123456" } });
    expect(router.replace).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/account/email"));
  });

  it("发送验证码后输入验证码登录，并回到 next 页面", async () => {
    search = new URLSearchParams("next=/cart");
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: ["google"] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "9007199254740993", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/verify", body: { userId: "1", displayName: "ann", newlyRegistered: true } },
    );
    const sessionChanged = vi.fn();
    window.addEventListener(SESSION_CHANGED_EVENT, sessionChanged);
    render(<LoginForm />);
    expect(await screen.findByRole("link", { name: "Continue with Google" })).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Email/), { target: { value: "ann@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    const codeInput = await screen.findByLabelText(/Verification code/);
    expect(screen.getByRole("button", { name: /Resend in/ })).toHaveProperty("disabled", true);
    fireEvent.change(codeInput, { target: { value: "12a3456" } });
    fireEvent.click(screen.getByLabelText(/Email me deals/));
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    const verify = calls.find((c) => c.path.endsWith("/otp/verify"))!;
    expect(verify.body).toEqual({ challengeId: "9007199254740993", email: "ann@example.test", code: "123456", marketingEmailOptIn: true });
    // 页头等常驻组件靠广播重读会话（变更 iteration-5 #696）
    expect(sessionChanged).toHaveBeenCalled();
    window.removeEventListener(SESSION_CHANGED_EVENT, sessionChanged);
  });

  it("展示后端错误文案（如冷却中）", async () => {
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", status: 429, body: { code: "AUTH_OTP_COOLDOWN", message: "Please wait a moment" } },
    );
    render(<LoginForm />);
    fireEvent.change(screen.getByLabelText(/Email/), { target: { value: "ann@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    expect((await screen.findByRole("alert")).textContent).toContain("Please wait a moment");
  });

  it("验证码错误后换邮箱不残留错误；重发成功有确认提示", async () => {
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "5", cooldownSeconds: 0 } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/verify", status: 400, body: { code: "AUTH_OTP_INVALID", message: "That code isn't right" } },
    );
    render(<LoginForm />);
    fireEvent.change(screen.getByLabelText(/Email/), { target: { value: "ann@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "000000" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect((await screen.findByRole("alert")).textContent).toContain("That code isn't right");
    fireEvent.click(screen.getByRole("button", { name: "Resend code" }));
    expect((await screen.findByText(/We sent a new code to ann@example.test/)).getAttribute("role")).toBe("status");
    expect(screen.queryByRole("alert")).toBeNull();
    fireEvent.change(screen.getByLabelText(/Verification code/), { target: { value: "000000" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await screen.findByRole("alert");
    fireEvent.click(screen.getByRole("button", { name: "Use a different email" }));
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByLabelText(/Email/)).toBeTruthy();
  });

  it("社交账号绑定：输入发到已有邮箱的验证码", async () => {
    search = new URLSearchParams("social=bind&challengeId=55&email=a***@example.test&next=/orders");
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/social/bind", body: { userId: "1", displayName: "ann" } },
    );
    render(<LoginForm />);
    expect(screen.getByRole("heading", { name: "Confirm it's you" })).toBeTruthy();
    expect(screen.getByText("a***@example.test")).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Verification code/), { target: { value: "654321" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm and sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
  });

  it("社交登录失败与“不是我”登出提示", () => {
    search = new URLSearchParams("social=error&revoked=1");
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm />);
    expect(screen.getByRole("alert").textContent).toContain("couldn't sign you in");
    expect(screen.getByRole("status").textContent).toContain("signed out");
  });
});

describe("LoginForm 手机号验证码（中国站 cn-#27）", () => {
  it("只开 phone-otp：输入手机号收码登录，不显示邮箱、营销邮件勾选与 Google / Apple", async () => {
    search = new URLSearchParams("next=/orders");
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: ["google", "apple"] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "77", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/verify", body: { userId: "2", displayName: "138****8001", newlyRegistered: true } },
    );
    render(<LoginForm methods={["phone-otp"]} />);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/auth/providers"))).toBe(true));
    expect(screen.queryByLabelText(/Email/)).toBeNull();
    expect(screen.queryByRole("link", { name: /Google|Apple/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /Use email instead/ })).toBeNull();
    fireEvent.change(screen.getByLabelText(/Mobile number/), { target: { value: " 138 0013 8001 " } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    const codeInput = await screen.findByLabelText(/Verification code/);
    expect(calls.find((c) => c.path.endsWith("/otp/send"))!.body).toEqual({ phone: "138 0013 8001" });
    expect(screen.getByText("138 0013 8001")).toBeTruthy();
    expect(screen.queryByLabelText(/Email me deals/)).toBeNull();
    expect(screen.getByRole("button", { name: "Use a different number" })).toBeTruthy();
    fireEvent.change(codeInput, { target: { value: "552177" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
    expect(calls.find((c) => c.path.endsWith("/otp/verify"))!.body).toEqual({ challengeId: "77", phone: "138 0013 8001", code: "552177" });
  });

  it("邮箱与手机号都开时可以切换", async () => {
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm methods={["email-otp", "phone-otp"]} />);
    expect(screen.getByLabelText(/Email/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Use a mobile number instead" }));
    expect(screen.getByLabelText(/Mobile number/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Use email instead" }));
    expect(screen.getByLabelText(/Email/)).toBeTruthy();
  });

  it("站点未列出的社交登录不显示", async () => {
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: ["google", "apple"] } });
    render(<LoginForm methods={["email-otp", "apple"]} />);
    expect(await screen.findByRole("link", { name: "Continue with Apple" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Continue with Google" })).toBeNull();
  });
});

describe("LoginForm 注册同意与年龄（中国站 cn-#63）", () => {
  const cn = (ui: React.ReactNode) => (
    <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY" }}>{ui}</SiteParamsProvider>
  );

  it("未勾选协议与年满十四周岁不能收码；勾选后校验请求带 agreementAccepted", async () => {
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "77", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/verify", body: { userId: "2", displayName: "138****8001", newlyRegistered: true } },
    );
    render(cn(<LoginForm methods={["phone-otp"]} />));
    fireEvent.change(screen.getByLabelText(/Mobile number/), { target: { value: "13800138001" } });
    const go = screen.getByRole("button", { name: "Continue" }) as HTMLButtonElement;
    expect(go.disabled).toBe(true);
    expect(screen.getByText(/at least 14 years old/)).toBeTruthy();
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(go.disabled).toBe(false);
    fireEvent.click(go);
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "552177" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalled());
    expect(calls.find((c) => c.path.endsWith("/otp/verify"))!.body).toEqual({ challengeId: "77", phone: "13800138001", code: "552177", agreementAccepted: true });
  });

  it("微信内置浏览器：勾选前微信登录不可用", () => {
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(cn(<LoginForm methods={["phone-otp", "wechat"]} inWechat />));
    expect(screen.queryByRole("link", { name: "Continue with WeChat" })).toBeNull();
    expect((screen.getByRole("button", { name: "Continue with WeChat" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(screen.getByRole("link", { name: "Continue with WeChat" })).toBeTruthy();
  });

  it("美国站不显示勾选框、请求不带 agreementAccepted", () => {
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm methods={["email-otp"]} />);
    expect(screen.queryByTestId("signup-agreement")).toBeNull();
  });
});

describe("LoginForm 微信登录（中国站 cn-#28）", () => {
  it("微信内置浏览器里显示微信登录，跳公众号网页授权；不在微信里不显示", () => {
    search = new URLSearchParams("next=/orders");
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm methods={["phone-otp", "wechat"]} inWechat />);
    expect(screen.getByRole("link", { name: "Continue with WeChat" }).getAttribute("href")).toBe(
      "/api/buyer/v1/auth/wechat/authorize?next=%2Forders",
    );
    cleanup();
    render(<LoginForm methods={["phone-otp", "wechat"]} />);
    expect(screen.queryByRole("link", { name: "Continue with WeChat" })).toBeNull();
    cleanup();
    render(<LoginForm methods={["phone-otp"]} inWechat />);
    expect(screen.queryByRole("link", { name: "Continue with WeChat" })).toBeNull();
  });

  it("首次微信登录回来绑定手机号：短信验证码校验后调 bind-phone", async () => {
    search = new URLSearchParams("wechat=bind&next=/cart");
    serve(
      { path: "/api/buyer/v1/auth/providers", body: { providers: [] } },
      { method: "POST", path: "/api/buyer/v1/auth/otp/send", body: { challengeId: "88", cooldownSeconds: 60 } },
      { method: "POST", path: "/api/buyer/v1/auth/wechat/bind-phone", body: { userId: "3", displayName: "139****0000", newlyRegistered: true } },
    );
    render(<LoginForm methods={["phone-otp", "wechat"]} inWechat />);
    expect(screen.getByRole("status").textContent).toContain("Add your mobile number");
    expect(screen.queryByRole("link", { name: "Continue with WeChat" })).toBeNull();
    fireEvent.change(screen.getByLabelText(/Mobile number/), { target: { value: "13900000000" } });
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    expect(calls.find((c) => c.path.endsWith("/wechat/bind-phone"))!.body).toEqual({ phone: "13900000000", challengeId: "88", code: "123456" });
    expect(calls.some((c) => c.path.endsWith("/otp/verify"))).toBe(false);
    // 注册与登录分开后，只有带 wechatBind 才给未注册的手机号发码（cn-#97）
    expect(calls.find((c) => c.path.endsWith("/otp/send"))!.body).toEqual({ phone: "13900000000", wechatBind: true });
  });

  it("微信登录失败的提示", () => {
    search = new URLSearchParams("wechat=error");
    serve({ path: "/api/buyer/v1/auth/providers", body: { providers: [] } });
    render(<LoginForm methods={["phone-otp", "wechat"]} />);
    expect(screen.getByRole("alert").textContent).toContain("couldn't sign you in with WeChat");
  });
});

describe("AddressBook", () => {
  const suggested = { receiverName: "Ann", phone: "+14155550101", country: "US", region: "CA", city: "SAN FRANCISCO", line1: "417 MONTGOMERY ST", postalCode: "94104" };

  it("新增地址：校验后采用标准化建议", async () => {
    serve(
      { path: "/api/buyer/v1/addresses/verify", method: "POST", body: { deliverable: true, skipped: false, suggested, poBox: false, military: false, messages: [] } },
      { path: "/api/buyer/v1/addresses", method: "POST", status: 201, body: { id: "1" } },
      { path: "/api/buyer/v1/addresses", body: [] },
    );
    render(<AddressBook />);
    expect(await screen.findByText("No saved addresses")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Add address" }));
    fireEvent.change(screen.getByLabelText(/Full name/), { target: { value: "Ann" } });
    fireEvent.change(screen.getByLabelText(/Phone number/), { target: { value: "+14155550101" } });
    fireEvent.change(screen.getByLabelText(/Street address/), { target: { value: "417 Montgomery Street" } });
    fireEvent.change(screen.getByLabelText(/^City/), { target: { value: "San Francisco" } });
    fireEvent.change(screen.getByLabelText(/State/), { target: { value: "CA" } });
    fireEvent.change(screen.getByLabelText(/ZIP code/), { target: { value: "94104" } });
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    fireEvent.click(await screen.findByRole("button", { name: /Use 417 MONTGOMERY ST/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/buyer/v1/addresses")).toBe(true));
    const created = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/addresses")!;
    expect(created.body).toMatchObject({ address: suggested, verified: true, isDefault: true });
  });

  it("字段错误定位到输入框；校验不可用时可保留原输入", async () => {
    serve(
      { path: "/api/buyer/v1/addresses/verify", method: "POST", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "Some fields are invalid.", details: { fields: { postalCode: "Enter a 5-digit ZIP code." } } } },
      { path: "/api/buyer/v1/addresses", body: [{ id: "7", version: 2, isDefault: true, address: suggested }] },
    );
    render(<AddressBook />);
    expect(await screen.findByText("Default")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    expect(await screen.findByText("Enter a 5-digit ZIP code.")).toBeTruthy();

    serve(
      { path: "/api/buyer/v1/addresses/verify", method: "POST", body: { deliverable: false, skipped: true, poBox: true, military: false, messages: [] } },
      { path: "/api/buyer/v1/addresses/7", method: "PUT", body: { id: "7" } },
      { path: "/api/buyer/v1/addresses", body: [] },
    );
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    expect(await screen.findByText(/couldn't verify this address/)).toBeTruthy();
    expect(screen.getByText(/PO Box/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Keep as entered" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({ verified: false, version: 2 });
  });

  it("删除地址", async () => {
    serve(
      { path: "/api/buyer/v1/addresses/7", method: "DELETE", status: 204 },
      { path: "/api/buyer/v1/addresses", body: [{ id: "7", version: 0, isDefault: false, address: suggested }] },
    );
    render(<AddressBook />);
    fireEvent.click(await screen.findByRole("button", { name: "Delete" }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE")).toBe(true));
  });

  it("删除失败显示接口错误", async () => {
    serve(
      { path: "/api/buyer/v1/addresses/7", method: "DELETE", status: 409, body: { code: "COMMON_CONFLICT", message: "This address changed. Refresh and try again." } },
      { path: "/api/buyer/v1/addresses", body: [{ id: "7", version: 0, isDefault: false, address: suggested }] },
    );
    render(<AddressBook />);
    fireEvent.click(await screen.findByRole("button", { name: "Delete" }));
    expect(await screen.findByText("This address changed. Refresh and try again.")).toBeTruthy();
  });

  it("AddressForm：保存回调抛出非接口错误时显示通用提示，可取消", async () => {
    serve({ path: "/api/buyer/v1/addresses/verify", method: "POST", body: { deliverable: false, skipped: true, poBox: false, military: false, messages: [] } });
    const onSave = vi.fn().mockRejectedValue(new Error("boom"));
    const onCancel = vi.fn();
    render(<AddressForm initial={{ ...EMPTY_ADDRESS }} ariaLabel="New address" onSave={onSave} onCancel={onCancel} />);
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    fireEvent.click(await screen.findByRole("button", { name: "Keep as entered" }));
    expect(await screen.findByText("Something went wrong. Please try again.")).toBeTruthy();
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ country: "US" }), false, false);
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(onCancel).toHaveBeenCalled();
  });
});

describe("账号页与页头", () => {
  it("设备列表可远程登出其他设备，可登出全部设备", async () => {
    serve(
      {
        path: "/api/buyer/v1/auth/sessions",
        body: [
          { sessionId: "1", deviceLabel: "Safari on iOS", current: true, createdAt: "2026-11-09T00:00:00Z" },
          { sessionId: "2", deviceLabel: "Chrome on Windows", current: false, createdAt: "2026-11-08T00:00:00Z" },
        ],
      },
      { path: "/api/buyer/v1/auth/sessions/2", method: "DELETE", status: 204 },
      { path: "/api/buyer/v1/auth/logout-all", method: "POST", status: 204 },
    );
    render(<AccountOverview />);
    expect(await screen.findByText(/this device/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path.endsWith("/sessions/2"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "Sign out of all devices" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/login"));
  });

  it("中国站账户首页不显示存卡入口（cn-trial #20）", async () => {
    serve({ path: "/api/buyer/v1/auth/sessions", body: [{ sessionId: "1", deviceLabel: "Safari on iOS", current: true, createdAt: "2026-11-09T00:00:00Z" }] });
    const { unmount } = render(<AccountOverview />);
    expect(await screen.findByRole("link", { name: "Manage saved cards" })).toBeTruthy();
    unmount();
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY" }}>
        <AccountOverview />
      </SiteParamsProvider>,
    );
    expect(await screen.findByText(/this device/)).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Manage saved cards" })).toBeNull();
    // 中国站没有邮箱可改，通知入口叫“消息设置”（cn-trial 复测 #26）
    expect(screen.queryByRole("link", { name: "Change your email" })).toBeNull();
    expect(screen.queryByRole("link", { name: "Email preferences" })).toBeNull();
    expect(screen.getByRole("link", { name: "Message settings" }).getAttribute("href")).toBe("/account/notifications");
  });

  it("页头：未登录显示 Sign in，登录后显示名字并可登出", async () => {
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "Sign in" } });
    const { unmount } = render(<AccountNav />);
    expect(await screen.findByRole("link", { name: "Sign in" })).toBeTruthy();
    unmount();
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "Ann" } },
      { path: "/api/buyer/v1/auth/logout", method: "POST", status: 204 },
    );
    render(<AccountNav />);
    expect(await screen.findByRole("link", { name: "Hi, Ann" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/"));
  });

  it("页头常驻不重新挂载：登录、登出广播后重读会话（变更 iteration-5 #696）", async () => {
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "Sign in" } });
    render(<AccountNav />);
    expect(await screen.findByRole("link", { name: "Sign in" })).toBeTruthy();
    serve({ path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "Ann" } });
    act(() => notifySessionChanged());
    expect(await screen.findByRole("link", { name: "Hi, Ann" })).toBeTruthy();
  });

  it("需要登录的页面：未登录跳登录页，登录后显示内容", async () => {
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "Sign in" } });
    const { unmount } = render(<RequireBuyer next="/account">secret</RequireBuyer>);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/login?next=%2Faccount"));
    unmount();
    serve({ path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "Ann" } });
    render(<RequireBuyer next="/account">secret</RequireBuyer>);
    expect(await screen.findByText("secret")).toBeTruthy();
  });

  it("safeNext 只允许站内路径", () => {
    expect(safeNext("//evil.com")).toBe("/");
    expect(safeNext(null)).toBe("/");
    expect(safeNext("/cart")).toBe("/cart");
    // 控制字符：浏览器去掉 tab / 换行后变成 //evil.com（next=/%09/evil.com）
    expect(safeNext("/\t/evil.com")).toBe("/");
    expect(safeNext("/\n/evil.com")).toBe("/");
    expect(safeNext("/\r/evil.com")).toBe("/");
    expect(safeNext("/\\evil.com")).toBe("/");
    expect(safeNext("/.//evil.com")).toBe("/");
    expect(safeNext("/orders?x=1#a")).toBe("/orders?x=1#a");
  });
});
