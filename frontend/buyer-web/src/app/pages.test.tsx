import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import CheckoutPage, { dynamic, generateMetadata } from "./checkout/page";
import RouteError from "./error";
import Loading from "./loading";
import NotFound from "./not-found";
import HomePage, { dynamic as homeDynamic } from "./page";

vi.mock("@/lib/api", () => ({ serverFetchPublic: vi.fn(async () => ({ floors: [] })) }));

describe("路由页面", () => {
  afterEach(cleanup);

  it("首页按请求渲染（不在构建时预渲染降级页，#686），有页面标题", async () => {
    render(await HomePage());
    expect(homeDynamic).toBe("force-dynamic");
    expect(screen.getByRole("heading", { level: 1, name: "Always exploring. Making your world better." })).toBeTruthy();
  });

  it("加载态是骨架屏", () => {
    render(<Loading />);
    expect(screen.getByRole("status", { name: "Loading" })).toBeTruthy();
  });

  it("路由错误边界可重试", () => {
    const reset = vi.fn();
    render(<RouteError error={new Error("boom")} reset={reset} />);
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(reset).toHaveBeenCalledOnce();
  });

  it("404 页给出回首页的链接与推荐入口（UAT E9）", () => {
    render(<NotFound />);
    expect(screen.getByRole("link", { name: "Go to homepage" }).getAttribute("href")).toBe("/");
    const nav = screen.getByRole("navigation", { name: "Popular destinations" });
    expect(nav.querySelectorAll("a")).toHaveLength(3);
    expect(screen.getByRole("link", { name: "Browse all categories" }).getAttribute("href")).toBe("/c");
  });

  it("结算页动态渲染且不被搜索引擎收录；没有 sid 时提示回购物车", async () => {
    render(await CheckoutPage({ searchParams: Promise.resolve({}) }));
    expect(dynamic).toBe("force-dynamic");
    expect((await generateMetadata()).robots).toEqual({ index: false });
    expect(screen.getByRole("heading", { level: 1, name: "Checkout" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Back to cart" }).getAttribute("href")).toBe("/cart");
  });
});
