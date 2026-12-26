import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import LoginPage, { generateMetadata as loginMeta } from "../login/page";
import AddressesPage from "./addresses/page";
import AccountPage, { generateMetadata } from "./page";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));
// 登录页按请求头判断是否在微信内置浏览器（cn-#28）
vi.mock("next/headers", () => ({ headers: async () => new Headers() }));
// 登录页在服务端读站点登录方式（cn-#27）；这里 fetch 永远挂起，站点设置直接给美国站缺省
vi.mock("@/lib/site", async (orig) => {
  const m = await orig<typeof import("@/lib/site")>();
  return { ...m, getSiteSettings: async () => m.DEFAULT_SITE_SETTINGS };
});

describe("账号相关路由", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("不被搜索引擎收录，未取到会话前显示骨架屏", async () => {
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
    expect((await generateMetadata()).robots).toEqual({ index: false });
    expect((await loginMeta()).robots).toEqual({ index: false });
    render(await AccountPage());
    render(<AddressesPage />);
    expect(screen.getAllByRole("status", { name: "Loading" }).length).toBeGreaterThan(0);
    render(await LoginPage({ searchParams: Promise.resolve({}) }));
    expect(screen.getByRole("heading", { name: /Sign in or create an account/ })).toBeTruthy();
  });
});
