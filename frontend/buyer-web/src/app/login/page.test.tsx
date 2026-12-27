import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import LoginPage from "./page";

const state = vi.hoisted(() => ({ ua: "", wechatBrowserLogin: false, alipayLogin: false, wechatWebLogin: false }));

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("next/headers", () => ({ headers: async () => new Headers({ "user-agent": state.ua }) }));
vi.mock("@/lib/site", async (orig) => {
  const m = await orig<typeof import("@/lib/site")>();
  return {
    ...m,
    getSiteSettings: async () => ({
      ...m.DEFAULT_SITE_SETTINGS,
      loginMethods: ["password", "phone-otp", "wechat"],
      wechatBrowserLogin: state.wechatBrowserLogin,
      alipayLogin: state.alipayLogin,
      wechatWebLogin: state.wechatWebLogin,
    }),
  };
});

const WECHAT = "Mozilla/5.0 (iPhone) MicroMessenger/8.0.50";
const wechatButton = () => screen.queryByRole("button", { name: /wechat/i });

async function open(ua: string, wechatBrowserLogin: boolean) {
  state.ua = ua;
  state.wechatBrowserLogin = wechatBrowserLogin;
  render(await LoginPage({ searchParams: Promise.resolve({}) }));
}

describe("登录页的微信登录按钮（cn-#121）", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {}))));
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("微信里打开、公众号没配置：不显示，手机号登录仍在", async () => {
    await open(WECHAT, false);
    expect(wechatButton()).toBeNull();
    expect(screen.getByRole("button", { name: /^sign in$/i })).toBeTruthy();
  });

  it("微信里打开、公众号已配置：显示", async () => {
    await open(WECHAT, true);
    expect(wechatButton()).not.toBeNull();
  });

  it("普通浏览器：公众号配置了也不显示", async () => {
    await open("Mozilla/5.0 Chrome/142", true);
    expect(wechatButton()).toBeNull();
  });
});

describe("登录页的支付宝入口（cn-#122）", () => {
  const DESKTOP = "Mozilla/5.0 (Windows NT 10.0) Chrome/142";
  const alipayButton = () => screen.queryByRole("button", { name: /alipay/i });
  beforeEach(() => vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {}))));
  afterEach(() => {
    cleanup();
    state.alipayLogin = false;
    vi.unstubAllGlobals();
  });

  it("没配齐或手机普通浏览器不显示，电脑浏览器显示", async () => {
    await open(DESKTOP, false);
    expect(alipayButton()).toBeNull();
    cleanup();
    state.alipayLogin = true;
    await open("Mozilla/5.0 (iPhone) Mobile Safari", false);
    expect(alipayButton()).toBeNull();
    cleanup();
    await open(DESKTOP, false);
    expect(alipayButton()).not.toBeNull();
  });

  it("首次登录回来（alipay=bind）显示绑定手机号页", async () => {
    state.alipayLogin = true;
    state.ua = DESKTOP;
    render(await LoginPage({ searchParams: Promise.resolve({ alipay: "bind" }) }));
    expect(screen.getByRole("heading", { name: "Add your mobile number" })).toBeTruthy();
  });
});

describe("登录页的微信扫码入口（cn-#129）", () => {
  const DESKTOP = "Mozilla/5.0 (Windows NT 10.0) Chrome/142";
  beforeEach(() => {
    state.wechatWebLogin = true;
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
  });
  afterEach(() => {
    cleanup();
    state.wechatWebLogin = false;
    vi.unstubAllGlobals();
  });

  it("只在电脑浏览器显示；没配网站应用时不显示", async () => {
    await open(DESKTOP, false);
    expect(wechatButton()).not.toBeNull();
    cleanup();
    await open("Mozilla/5.0 (iPhone) Mobile Safari", false);
    expect(wechatButton()).toBeNull();
    cleanup();
    state.wechatWebLogin = false;
    await open(DESKTOP, false);
    expect(wechatButton()).toBeNull();
  });

  it("首次扫码回来（wechat=bind）可以用密码绑定手机号", async () => {
    state.ua = DESKTOP;
    render(await LoginPage({ searchParams: Promise.resolve({ wechat: "bind" }) }));
    expect(screen.getByRole("heading", { name: "Add your mobile number" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "I have an account and password" })).toBeTruthy();
  });
});
