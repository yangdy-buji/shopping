import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ChallengeProvider } from "@/components/challenge/challenge";
import { checkPassword, isPasswordAcceptable } from "@/lib/password";
import { challengeSiteKey } from "@/lib/site";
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
const tab = (name: string) => fireEvent.click(screen.getByRole("tab", { name }));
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
    tab("With a text message");
    type(/Mobile number/, "13800138001");
    click("Get a code");
    const alert = await screen.findByRole("alert");
    expect(alert.querySelector("a")?.getAttribute("href")).toBe("/login/register");
    type(/Verification code/, "552177");
    expect(disabled("Sign in")).toBe(true);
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
      tab("With a text message");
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

  it("短信登录：切走再切回来验证码还有效；换了手机号要重新获取", async () => {
    routes = [{ method: "POST", path: `${AUTH}/otp/send`, body: sent }];
    render(<PhoneLoginForm sms wechat={false} />);
    tab("With a text message");
    type(/Mobile number/, "13800138001");
    click("Get a code");
    await screen.findByText(/We sent a 6-digit code/);
    expect(disabled("Resend in 60s")).toBe(true);
    type(/Verification code/, "552177");
    tab("With a password");
    tab("With a text message");
    expect(disabled("Sign in")).toBe(false);
    type(/Mobile number/, "13800138002");
    expect((screen.getByLabelText(/Verification code/) as HTMLInputElement).value).toBe("");
    expect(disabled("Sign in")).toBe(true);
    expect(disabled("Get a code")).toBe(false);
  });

  it("页签可用方向键切换；不开放短信登录时没有页签", () => {
    render(<PhoneLoginForm sms wechat={false} />);
    const first = screen.getByRole("tab", { name: "With a password" });
    expect(first.getAttribute("aria-selected")).toBe("true");
    fireEvent.keyDown(first, { key: "ArrowRight" });
    const second = screen.getByRole("tab", { name: "With a text message" });
    expect(second.getAttribute("aria-selected")).toBe("true");
    expect(document.activeElement).toBe(second);
    cleanup();
    render(<PhoneLoginForm sms={false} wechat={false} />);
    expect(screen.queryByRole("tab")).toBeNull();
    expect(screen.getByLabelText(/^Password/)).toBeTruthy();
  });

  it("眼睛按钮切换显示密码，不提交表单", () => {
    render(<PhoneLoginForm sms wechat={false} />);
    type(/Mobile number/, "13800138001");
    type(/^Password/, "x7k9m2p4");
    click("Show password");
    expect(screen.getByLabelText(/^Password/).getAttribute("type")).toBe("text");
    expect(screen.getByRole("button", { name: "Show password" }).getAttribute("aria-pressed")).toBe("true");
    expect(calls.some((c) => c.path.includes("/password/login"))).toBe(false);
  });

  it("微信内：微信登录可直接点，没勾选协议先问；微信外不显示", () => {
    render(<PhoneLoginForm sms wechat />);
    click("Continue with WeChat");
    expect(screen.getByRole("link", { name: "Agree and continue" }).getAttribute("href")).toBe(`${AUTH}/wechat/authorize?next=%2F`);
    click("Cancel");
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(screen.getByRole("link", { name: "Continue with WeChat" }).getAttribute("href")).toBe(`${AUTH}/wechat/authorize?next=%2F`);
    cleanup();
    render(<PhoneLoginForm sms={false} wechat={false} />);
    expect(screen.queryByRole("button", { name: "Continue with WeChat" })).toBeNull();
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

  it("没勾选协议：先弹窗，取消不发码，同意后接着发码", async () => {
    routes = ok;
    render(<RegisterForm />);
    type(/Mobile number/, "13800138001");
    click("Get a code");
    expect(screen.getByRole("dialog", { name: "Please agree to continue" })).toBeTruthy();
    click("Cancel");
    expect(screen.queryByRole("dialog")).toBeNull();
    expect((screen.getByTestId("signup-agreement") as HTMLInputElement).checked).toBe(false);
    expect(calls.some((c) => c.path.includes("/register/otp"))).toBe(false);
    click("Get a code");
    click("Agree and continue");
    await screen.findByLabelText(/Verification code/);
    type(/Verification code/, "552177");
    click("Create account");
    await waitFor(() => expect(body("POST", `${AUTH}/register`)).toMatchObject({ agreementAccepted: true }));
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

describe("阿里云人机验证（cn-#98）", () => {
  const required = { status: 429, body: { code: "RISK_CHALLENGE_REQUIRED", message: "Try again later", details: { challengeProvider: "ALIYUN_CAPTCHA" } } };
  let options: Record<string, unknown> | undefined;
  const show = vi.fn();
  const sends = () => calls.filter((c) => c.path === `${AUTH}/register/otp`).map((c) => c.body);

  beforeEach(() => {
    options = undefined;
    show.mockClear();
    window.initAliyunCaptcha = (o) => {
      options = o;
      (o.getInstance as (i: unknown) => void)({ show });
    };
  });
  afterEach(() => {
    delete window.initAliyunCaptcha;
  });

  it("站点 key 按提供方校验格式", () => {
    expect(challengeSiteKey("ALIYUN_CAPTCHA", "pfx1:scene1")).toBe("pfx1:scene1");
    expect(challengeSiteKey("ALIYUN_CAPTCHA", "pfx1")).toBeUndefined();
    expect(challengeSiteKey("TURNSTILE", "pfx1:scene1")).toBeUndefined();
    expect(challengeSiteKey("TURNSTILE", "1x00000000000000000000AA")).toBe("1x00000000000000000000AA");
    expect(challengeSiteKey(undefined, "1x00000000000000000000AA")).toBeUndefined();
  });

  it("注册发码：点一次直接弹出验证，通过后自动发送，页面不出现提示和验证按钮（cn-#155）", async () => {
    routes = [{ method: "POST", path: `${AUTH}/register/otp`, ...required }];
    render(<ChallengeProvider siteKey="pfx1:scene1"><RegisterForm /></ChallengeProvider>);
    type(/Mobile number/, "13800138001");
    fireEvent.click(screen.getByRole("checkbox"));
    click("Get a code");
    await waitFor(() => expect(show).toHaveBeenCalledTimes(1));
    expect(options).toMatchObject({ SceneId: "scene1", mode: "popup" });
    expect(document.querySelector<HTMLElement>(options!.button as string)?.hidden).toBe(true);
    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.queryByRole("button", { name: "Start security check" })).toBeNull();

    routes = [{ method: "POST", path: `${AUTH}/register/otp`, body: sent }];
    act(() => (options!.success as (p: string) => void)("verify-param"));
    await screen.findByLabelText(/^Verification code/);
    expect(sends()).toEqual([{ phone: "13800138001" }, { phone: "13800138001", challengeToken: "verify-param" }]);
    expect(screen.queryByTestId("challenge")).toBeNull();
  });

  it("关掉验证弹窗后再点一次会重新弹出", async () => {
    routes = [{ method: "POST", path: `${AUTH}/register/otp`, ...required }];
    render(<ChallengeProvider siteKey="pfx1:scene1"><RegisterForm /></ChallengeProvider>);
    type(/Mobile number/, "13800138001");
    fireEvent.click(screen.getByRole("checkbox"));
    click("Get a code");
    await waitFor(() => expect(show).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(disabled("Get a code")).toBe(false));
    click("Get a code");
    await waitFor(() => expect(show).toHaveBeenCalledTimes(2));
  });

  it("验证没通过时提示重试，不反复弹窗", async () => {
    routes = [{ method: "POST", path: `${AUTH}/register/otp`, ...required }];
    render(<ChallengeProvider siteKey="pfx1:scene1"><RegisterForm /></ChallengeProvider>);
    type(/Mobile number/, "13800138001");
    fireEvent.click(screen.getByRole("checkbox"));
    click("Get a code");
    await waitFor(() => expect(show).toHaveBeenCalledTimes(1));
    act(() => (options!.success as (p: string) => void)("bad-param"));
    expect((await screen.findByRole("alert")).textContent).toContain("Please try again");
    expect(show).toHaveBeenCalledTimes(1);
    expect(sends()).toHaveLength(2);
  });

  it("密码连错多次后弹出验证，通过后自动登录；处理过的令牌不再带", async () => {
    routes = [{ method: "POST", path: `${AUTH}/password/login`, ...required }];
    render(<ChallengeProvider siteKey="pfx1:scene1"><PhoneLoginForm sms wechat={false} /></ChallengeProvider>);
    type(/Mobile number/, "13800138001");
    type(/^Password/, "x7k9m2p4");
    click("Sign in");
    await waitFor(() => expect(show).toHaveBeenCalledTimes(1));
    routes = [{ method: "POST", path: `${AUTH}/password/login`, status: 422, body: { code: "AUTH_PHONE_LOGIN_FAILED", message: "Incorrect." } }];
    act(() => (options!.success as (p: string) => void)("verify-param"));
    expect((await screen.findByRole("alert")).textContent).toContain("Incorrect.");
    expect(calls.at(-1)?.body).toMatchObject({ challengeToken: "verify-param" });
    expect(screen.queryByTestId("challenge")).toBeNull();
    click("Sign in");
    await waitFor(() => expect(calls.filter((c) => c.path === `${AUTH}/password/login`)).toHaveLength(3));
    expect(calls.at(-1)?.body).not.toHaveProperty("challengeToken", "verify-param");
  });
});
