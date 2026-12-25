import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import LoginPage from "./page";

const state = vi.hoisted(() => ({ ua: "", wechatBrowserLogin: false }));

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
