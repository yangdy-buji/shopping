import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { canUseAlipayLogin, canUseWechatWebLogin } from "@/lib/device";
import { PhoneLoginForm } from "./phone-login-form";
import { SocialBindForm } from "./social-bind-form";
import { SocialIdentities } from "./social-identities";

/** 支付宝登录（cn-#122）与微信扫码登录（cn-#129）：按钮显示条件、首次登录绑定手机号、账户页绑定与解绑。 */
const router = { replace: vi.fn(), refresh: vi.fn(), push: vi.fn() };
let search = new URLSearchParams();
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => search }));

const AUTH = "/api/buyer/v1/auth";
let replies: Record<string, unknown> = {};
const calls: { key: string; body?: unknown }[] = [];

beforeEach(() => {
  search = new URLSearchParams();
  replies = {};
  calls.length = 0;
  router.replace.mockReset();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${url}`;
      calls.push({ key, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const found = key in replies;
      return new Response(JSON.stringify(found ? replies[key] : { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: found ? 200 : 404,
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
const click = (name: string | RegExp) => fireEvent.click(screen.getByRole("button", { name }));
const body = (key: string) => calls.find((c) => c.key === key)?.body;

describe("canUseAlipayLogin", () => {
  it("电脑浏览器和支付宝里可用，手机普通浏览器和微信里不可用", () => {
    const iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile/15E148";
    expect(canUseAlipayLogin({ userAgent: "Mozilla/5.0 (Windows NT 10.0) Chrome/142" })).toBe(true);
    expect(canUseAlipayLogin({ userAgent: `${iphone} AlipayClient/10.6` })).toBe(true);
    expect(canUseAlipayLogin({ userAgent: `${iphone} Safari/604.1` })).toBe(false);
    expect(canUseAlipayLogin({ userAgent: "Mozilla/5.0 (Windows NT 10.0) MicroMessenger/7.0" })).toBe(false);
  });
});

describe("canUseWechatWebLogin", () => {
  it("只在电脑浏览器可用", () => {
    expect(canUseWechatWebLogin({ userAgent: "Mozilla/5.0 (Windows NT 10.0) Chrome/142" })).toBe(true);
    expect(canUseWechatWebLogin({ userAgent: "Mozilla/5.0 (Windows NT 10.0) MicroMessenger/7.0" })).toBe(false);
    expect(canUseWechatWebLogin({ userAgent: "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile/15E148 Safari/604.1" })).toBe(false);
  });
});

describe("登录页的微信扫码按钮", () => {
  it("没勾选协议也能点：弹窗说明，同意后去微信二维码页，取消则不勾选", () => {
    render(<PhoneLoginForm sms wechat={false} wechatWeb alipay />);
    click(/WeChat/);
    const dialog = screen.getByRole("dialog", { name: "Please agree to continue" });
    expect(dialog.textContent).toMatch(/at least 14 years old/);
    fireEvent.keyDown(dialog, { key: "Escape" });
    expect(screen.queryByRole("dialog")).toBeNull();
    expect((screen.getByTestId("signup-agreement") as HTMLInputElement).checked).toBe(false);
    click(/Alipay/);
    const go = screen.getByRole("link", { name: "Agree and continue" });
    expect(go.getAttribute("href")).toBe(`${AUTH}/alipay/authorize?next=%2F`);
    go.addEventListener("click", (e) => e.preventDefault());
    fireEvent.click(go);
    expect(screen.queryByRole("dialog")).toBeNull();
    expect((screen.getByTestId("signup-agreement") as HTMLInputElement).checked).toBe(true);
  });

  it("勾选协议后去微信二维码页，带上回跳地址", () => {
    search = new URLSearchParams("next=/cart");
    render(<PhoneLoginForm sms wechat={false} wechatWeb />);
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(screen.getByRole("link", { name: /WeChat/ }).getAttribute("href")).toBe(`${AUTH}/wechat/web/authorize?next=%2Fcart`);
  });

  it("微信与账号已绑的不一致时有提示", () => {
    search = new URLSearchParams("wechat=conflict");
    render(<PhoneLoginForm sms wechat={false} wechatWeb />);
    expect(screen.getByRole("alert").textContent).toMatch(/does not match/);
  });
});

describe("登录页的支付宝按钮", () => {
  it("勾选协议后直接跳转，带上回跳地址", () => {
    search = new URLSearchParams("next=/cart");
    render(<PhoneLoginForm sms wechat={false} alipay />);
    fireEvent.click(screen.getByTestId("signup-agreement"));
    expect(screen.getByRole("link", { name: /Alipay/ }).getAttribute("href")).toBe(`${AUTH}/alipay/authorize?next=%2Fcart`);
  });

  it("不可用时不显示；取消或失败回来有提示", () => {
    search = new URLSearchParams("alipay=cancelled");
    render(<PhoneLoginForm sms wechat={false} />);
    expect(screen.queryByRole("button", { name: /Alipay/ })).toBeNull();
    expect(screen.getByRole("alert").textContent).toMatch(/cancelled/);
  });
});

describe("SocialBindForm", () => {
  it("短信验证码：同意协议才发码，验证后登录并回 next", async () => {
    search = new URLSearchParams("alipay=bind&next=/cart");
    replies = {
      [`POST ${AUTH}/otp/send`]: { challengeId: "31", cooldownSeconds: 60 },
      [`POST ${AUTH}/alipay/bind-phone`]: { userId: "1", displayName: "138****8001" },
    };
    render(<SocialBindForm provider="alipay" />);
    type(/Mobile number/, "13800138001");
    click("Get a code");
    expect(calls.some((c) => c.key.includes("/otp/send"))).toBe(false);
    click("Agree and continue");
    await screen.findByLabelText(/Verification code/);
    expect(body(`POST ${AUTH}/otp/send`)).toMatchObject({ phone: "13800138001", wechatBind: true });
    type(/Verification code/, "123456");
    click("Finish and sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    expect(body(`POST ${AUTH}/alipay/bind-phone`)).toEqual({ phone: "13800138001", challengeId: "31", code: "123456", agreementAccepted: true });
  });

  it("已有账号用密码验证，不发短信", async () => {
    search = new URLSearchParams("alipay=bind");
    replies = { [`POST ${AUTH}/alipay/bind-phone`]: { userId: "1", displayName: "138****8001" } };
    render(<SocialBindForm provider="alipay" />);
    click("I have an account and password");
    type(/Mobile number/, "13800138001");
    type(/^Password/, "x7k9m2p4");
    click("Finish and sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/"));
    expect(body(`POST ${AUTH}/alipay/bind-phone`)).toEqual({ phone: "13800138001", password: "x7k9m2p4" });
    expect(calls.some((c) => c.key.includes("/otp/send"))).toBe(false);
  });
});

describe("微信首次扫码登录", () => {
  it("用密码确认时提交到微信的绑定接口", async () => {
    search = new URLSearchParams("wechat=bind&next=/cart");
    replies = { [`POST ${AUTH}/wechat/bind-phone`]: { userId: "1", displayName: "138****8001" } };
    render(<SocialBindForm provider="wechat" />);
    expect(screen.getByText(/first time signing in with WeChat/)).toBeTruthy();
    click("I have an account and password");
    type(/Mobile number/, "13800138001");
    type(/^Password/, "x7k9m2p4");
    click("Finish and sign in");
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cart"));
    expect(body(`POST ${AUTH}/wechat/bind-phone`)).toEqual({ phone: "13800138001", password: "x7k9m2p4" });
  });
});

describe("账户页", () => {
  const LIST = `GET ${AUTH}/social/identities`;

  it("没绑定时给绑定入口；不可用时整块不显示", async () => {
    replies = { [LIST]: [] };
    const { unmount } = render(<SocialIdentities alipay />);
    expect((await screen.findByRole("link", { name: "Link" })).getAttribute("href")).toBe(`${AUTH}/alipay/link`);
    unmount();

    const { container } = render(<SocialIdentities />);
    await waitFor(() => expect(calls.filter((c) => c.key === LIST)).toHaveLength(2));
    expect(container.textContent).toBe("");
  });

  it("微信：没绑定时给绑定入口，绑定后说明解绑对小程序的影响", async () => {
    replies = { [LIST]: [{ provider: "ALIPAY" }] };
    const { unmount } = render(<SocialIdentities alipay wechat />);
    expect((await screen.findByRole("link", { name: "Link" })).getAttribute("href")).toBe(`${AUTH}/wechat/web/link`);
    unmount();

    search = new URLSearchParams("wechat=linked");
    replies = { [LIST]: [{ provider: "WECHAT" }] };
    render(<SocialIdentities wechat />);
    expect(await screen.findByText(/mini program/)).toBeTruthy();
    expect(screen.getByRole("status").textContent).toMatch(/WeChat is linked/);
    expect(screen.queryByRole("link", { name: "Link" })).toBeNull();
  });

  it("绑定后可以解绑，再出现绑定入口", async () => {
    search = new URLSearchParams("alipay=linked");
    replies = { [LIST]: [{ provider: "ALIPAY" }], [`DELETE ${AUTH}/social/identities/ALIPAY`]: {} };
    render(<SocialIdentities alipay />);
    expect(await screen.findByText(/sign in with your mobile number after removing/)).toBeTruthy();
    expect(screen.getByRole("status").textContent).toMatch(/linked/);
    expect(screen.queryByRole("link", { name: "Link" })).toBeNull();
    click("Remove");
    expect(await screen.findByRole("link", { name: "Link" })).toBeTruthy();
    // 解绑后不再说“已绑定”
    expect(screen.queryByRole("status")).toBeNull();
  });
});
