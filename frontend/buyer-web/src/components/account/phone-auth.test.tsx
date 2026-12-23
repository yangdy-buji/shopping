import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { checkPassword, isPasswordAcceptable } from "@/lib/password";
import { ForgotPasswordForm } from "./forgot-password-form";
import { PasswordSettings } from "./password-settings";
import { PhoneLoginForm } from "./phone-login-form";
import { RegisterForm } from "./register-form";

/** 中国站注册与登录分离（cn-#97）：注册、密码登录、短信登录、忘记密码、设置密码。 */
const router = { replace: vi.fn(), refresh: vi.fn(), push: vi.fn() };
let search = new URLSearchParams();
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => search }));

type Route = { method: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: unknown }[] = [];
const AUTH = "/api/buyer/v1/auth";
const session = { userId: "1", displayName: "138****8001" };
const sent = { challengeId: "9007199254740993", cooldownSeconds: 60 };

beforeEach(() => {
  search = new URLSearchParams();
  routes = [];
  calls.length = 0;
  localStorage.clear();
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = routes.find((r) => r.method === method && r.path === path);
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

const type = (label: RegExp, value: string) => fireEvent.change(screen.getByLabelText(label), { target: { value } });
const click = (name: string) => fireEvent.click(screen.getByRole("button", { name }));
const disabled = (name: string) => (screen.getByRole("button", { name }) as HTMLButtonElement).disabled;
const body = (method: string, path: string) => calls.find((c) => c.method === method && c.path === path)?.body;

describe("密码规则", () => {
  it("8–64 位、同时含字母和数字、不含空格与中文", () => {
    expect(isPasswordAcceptable("x7k9m2p4")).toBe(true);
    expect(checkPassword("x7k9m2p").length).toBe(false);
    expect(checkPassword("a1".repeat(33)).length).toBe(false);
    expect(checkPassword("83920174").letterAndDigit).toBe(false);
    expect(checkPassword("tigerlake").letterAndDigit).toBe(false);
    expect(checkPassword("x7k9 m2p4").characters).toBe(false);
    expect(checkPassword("密码x7k9m2").characters).toBe(false);
  });
});

describe("PhoneLoginForm", () => {
  it("默认手机号加密码登录，不发短信，登录后回 next", async () => {
    search = new URLSearchParams("next=/orders");
    routes = [{ method: "POST", path: `${AUTH}/password/login`, body: session }];
    render(<PhoneLoginForm sms wechat={false} />);
    type(/Mobile number/, " 13800138001 ");
    type(/^Password/, "x7k9m2p4");
    click("Sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
    expect(body("POST", `${AUTH}/password/login`)).toEqual({ phone: "13800138001", password: "x7k9m2p4" });
    expect(calls.some((c) => c.path.includes("/otp"))).toBe(false);
  });

  it("密码错误显示后端文案，注册与忘记密码入口带回跳地址、不带手机号", async () => {
    search = new URLSearchParams("next=/orders");
    routes = [{ method: "POST", path: `${AUTH}/password/login`, status: 422, body: { code: "AUTH_PHONE_LOGIN_FAILED", message: "Incorrect phone number or password." } }];
    render(<PhoneLoginForm sms wechat={false} />);
    type(/Mobile number/, "13800138001");
    type(/^Password/, "wrong");
    click("Sign in");
    expect((await screen.findByRole("alert")).textContent).toContain("Incorrect phone number or password.");
    expect(screen.getByRole("link", { name: "Create an account" }).getAttribute("href")).toBe("/login/register?next=%2Forders");
    expect(screen.getByRole("link", { name: "Forgot your password?" }).getAttribute("href")).toBe("/login/forgot-password?next=%2Forders");
    expect(router.replace).not.toHaveBeenCalled();
  });

  it("短信登录：未注册时引导注册", async () => {
    routes = [{ method: "POST", path: `${AUTH}/otp/send`, status: 422, body: { code: "AUTH_PHONE_NOT_REGISTERED", message: "Not registered yet." } }];
    render(<PhoneLoginForm sms wechat={false} />);
    click("Sign in with a text message code");
    type(/Mobile number/, "13800138001");
    click("Get a code");
    const alert = await screen.findByRole("alert");
    expect(alert.querySelector("a")?.getAttribute("href")).toBe("/login/register");
    expect(screen.queryByLabelText(/Verification code/)).toBeNull();
  });

  it("短信登录后没设过密码的提示设置一次，之后不再打断", async () => {
    search = new URLSearchParams("next=/cart");
    routes = [
      { method: "POST", path: `${AUTH}/otp/send`, body: sent },
      { method: "POST", path: `${AUTH}/otp/verify`, body: session },
      { method: "GET", path: `${AUTH}/password`, body: { available: true, passwordSet: false } },
    ];
    const signIn = async () => {
      render(<PhoneLoginForm sms wechat={false} />);
      click("Sign in with a text message code");
      type(/Mobile number/, "13800138001");
      click("Get a code");
      fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "55 2177" } });
      click("Sign in");
    };
    await signIn();
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/account/password?next=%2Fcart"));
    expect(body("POST", `${AUTH}/otp/verify`)).toEqual({ challengeId: sent.challengeId, phone: "13800138001", code: "552177" });
    cleanup();
    router.replace.mockReset();
    await signIn();
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
  });

  it("微信内：微信登录在最前，勾选协议后可用；微信外不显示", () => {
    render(<PhoneLoginForm sms wechat />);
    expect(disabled("Continue with WeChat")).toBe(true);
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(screen.getByRole("link", { name: "Continue with WeChat" }).getAttribute("href")).toBe(`${AUTH}/wechat/authorize?next=%2F`);
    cleanup();
    render(<PhoneLoginForm sms={false} wechat={false} />);
    expect(screen.queryByRole("button", { name: "Continue with WeChat" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Sign in with a text message code" })).toBeNull();
  });

  it("已登录直接回 next；为敏感操作重新登录时留在登录页", async () => {
    search = new URLSearchParams("next=/cart");
    routes = [{ method: "GET", path: `${AUTH}/session`, body: session }];
    render(<PhoneLoginForm sms wechat={false} />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    cleanup();
    router.replace.mockReset();
    calls.length = 0;
    search = new URLSearchParams("next=/account/password&reauth=1");
    render(<PhoneLoginForm sms wechat={false} />);
    await waitFor(() => expect(calls.some((c) => c.path === `${AUTH}/session`)).toBe(true));
    expect(screen.getByRole("status").textContent).toContain("sign in again");
    expect(router.replace).not.toHaveBeenCalled();
  });
});

describe("RegisterForm", () => {
  const toProfile = async () => {
    render(<RegisterForm />);
    type(/Mobile number/, "13800138001");
    expect(disabled("Get a code")).toBe(true);
    fireEvent.click(screen.getByTestId("signup-agreement"));
    click("Get a code");
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "552177" } });
    click("Create account");
    await screen.findByRole("heading", { name: "Set your password and name" });
  };
  const ok: Route[] = [
    { method: "POST", path: `${AUTH}/register/otp`, body: sent },
    { method: "POST", path: `${AUTH}/register`, body: { ...session, newlyRegistered: true } },
  ];

  it("勾选协议后收码、注册，再设密码与昵称", async () => {
    search = new URLSearchParams("next=/cart");
    routes = [...ok, { method: "PUT", path: `${AUTH}/password`, status: 204 }, { method: "PUT", path: "/api/buyer/v1/account/profile", body: { nickname: "小明" } }];
    await toProfile();
    expect(body("POST", `${AUTH}/register`)).toEqual({ challengeId: sent.challengeId, phone: "13800138001", code: "552177", agreementAccepted: true });
    expect(router.replace).not.toHaveBeenCalled();
    type(/New password/, "abcdefgh");
    expect(disabled("Save")).toBe(true);
    expect([...screen.getByTestId("password-rules").children].map((li) => li.getAttribute("data-met"))).toEqual(["true", "false", "true"]);
    type(/New password/, "x7k9m2p4");
    type(/Name \(optional\)/, "小明");
    click("Save");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    expect(body("PUT", `${AUTH}/password`)).toEqual({ newPassword: "x7k9m2p4" });
    expect(body("PUT", "/api/buyer/v1/account/profile")).toEqual({ nickname: "小明" });
  });

  it("可以以后再说，不设密码与昵称", async () => {
    routes = ok;
    await toProfile();
    expect(disabled("Save")).toBe(true);
    click("Maybe later");
    expect(router.replace).toHaveBeenCalledWith("/");
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });

  it("昵称被拒后再提交不重复设密码", async () => {
    routes = [...ok, { method: "PUT", path: `${AUTH}/password`, status: 204 }, { method: "PUT", path: "/api/buyer/v1/account/profile", status: 400, body: { code: "USER_PROFILE_INVALID", message: "Bad name" } }];
    await toProfile();
    type(/New password/, "x7k9m2p4");
    type(/Name \(optional\)/, "x");
    click("Save");
    expect((await screen.findByRole("alert")).textContent).toContain("Bad name");
    click("Save");
    await waitFor(() => expect(calls.filter((c) => c.path.endsWith("/profile"))).toHaveLength(2));
    expect(calls.filter((c) => c.method === "PUT" && c.path === `${AUTH}/password`)).toHaveLength(1);
  });

  it("手机号已注册：不进入验证码步骤，引导登录", async () => {
    routes = [{ method: "POST", path: `${AUTH}/register/otp`, status: 409, body: { code: "AUTH_PHONE_REGISTERED", message: "Already registered." } }];
    render(<RegisterForm />);
    type(/Mobile number/, "13800138001");
    fireEvent.click(screen.getByTestId("signup-agreement"));
    click("Get a code");
    expect((await screen.findByRole("alert")).querySelector("a")?.getAttribute("href")).toBe("/login");
    expect(screen.queryByLabelText(/Verification code/)).toBeNull();
  });
});

describe("ForgotPasswordForm", () => {
  it("验证码加新密码，成功后直接登录", async () => {
    search = new URLSearchParams("next=/orders");
    routes = [
      { method: "POST", path: `${AUTH}/password/reset/otp`, body: sent },
      { method: "POST", path: `${AUTH}/password/reset`, body: session },
    ];
    render(<ForgotPasswordForm />);
    type(/Mobile number/, "13800138001");
    click("Get a code");
    fireEvent.change(await screen.findByLabelText(/Verification code/), { target: { value: "552177" } });
    expect(disabled("Save and sign in")).toBe(true);
    type(/New password/, "x7k9m2p4");
    click("Save and sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
    expect(body("POST", `${AUTH}/password/reset`)).toEqual({ challengeId: sent.challengeId, phone: "13800138001", code: "552177", newPassword: "x7k9m2p4" });
  });
});

describe("PasswordSettings", () => {
  const status = (passwordSet: boolean, available = true): Route => ({ method: "GET", path: `${AUTH}/password`, body: { available, passwordSet } });

  it("已有密码：须填当前密码", async () => {
    routes = [status(true), { method: "PUT", path: `${AUTH}/password`, status: 204 }];
    render(<PasswordSettings />);
    await screen.findByRole("heading", { name: "Change your password" });
    type(/New password/, "x7k9m2p4");
    expect(disabled("Save")).toBe(true);
    type(/Current password/, "old1pass");
    click("Save");
    expect((await screen.findByRole("status")).textContent).toContain("has been saved");
    expect(body("PUT", `${AUTH}/password`)).toEqual({ currentPassword: "old1pass", newPassword: "x7k9m2p4" });
  });

  it("首次设置：登录太久先去重新登录；可以以后再说", async () => {
    search = new URLSearchParams("next=/cart");
    routes = [status(false), { method: "PUT", path: `${AUTH}/password`, status: 401, body: { code: "AUTH_REAUTH_REQUIRED", message: "Sign in again" } }];
    render(<PasswordSettings />);
    await screen.findByRole("heading", { name: "Set a password" });
    expect(screen.queryByLabelText(/Current password/)).toBeNull();
    type(/New password/, "x7k9m2p4");
    click("Save");
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/login?next=%2Faccount%2Fpassword&reauth=1"));
    click("Maybe later");
    expect(router.replace).toHaveBeenCalledWith("/cart");
  });

  it("不支持密码登录的账号给出说明", async () => {
    routes = [status(false, false)];
    render(<PasswordSettings />);
    expect(await screen.findByText(/not available for this account/)).toBeTruthy();
  });
});
