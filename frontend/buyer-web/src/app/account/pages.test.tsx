import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import LoginPage, { metadata as loginMeta } from "../login/page";
import AddressesPage from "./addresses/page";
import AccountPage, { metadata } from "./page";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));

describe("账号相关路由", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("不被搜索引擎收录，未取到会话前显示骨架屏", () => {
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
    expect(metadata.robots).toEqual({ index: false });
    expect(loginMeta.robots).toEqual({ index: false });
    render(<AccountPage />);
    render(<AddressesPage />);
    expect(screen.getAllByRole("status", { name: "Loading" }).length).toBeGreaterThan(0);
    render(<LoginPage />);
    expect(screen.getByRole("heading", { name: /Sign in or create an account/ })).toBeTruthy();
  });
});
