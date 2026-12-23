import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { isValidElement, type ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import CheckoutPage, { dynamic, generateMetadata } from "./checkout/page";
import RouteError from "./error";
import GlobalError from "./global-error";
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

  it("故事区按钮按名称或 slug 找服饰类目：英文与中文类目名都认（review 2026-12-19）", async () => {
    const { serverFetchPublic } = await import("@/lib/api");
    const serveCategories = (categories: unknown[]) =>
      vi.mocked(serverFetchPublic).mockImplementation(async (path: string) =>
        (path.endsWith("/catalog/categories") ? categories : { floors: [] }) as never,
      );
    try {
      for (const [category, href] of [
        [{ id: "3", slug: "womens-apparel", name: "Women" }, "/c/womens-apparel-3"],
        [{ id: "8", slug: "fushi", name: "服饰" }, "/c/fushi-8"],
        [{ id: "9", slug: "nvzhuang", name: "女士服装" }, "/c/nvzhuang-9"],
      ] as const) {
        serveCategories([{ id: "1", slug: "kitchen", name: "Kitchen" }, category]);
        render(await HomePage());
        expect(screen.getByRole("link", { name: "Shop apparel" }).getAttribute("href")).toBe(href);
        cleanup();
      }
      // 没有服饰类目：不显示按钮
      serveCategories([{ id: "1", slug: "kitchen", name: "厨房" }]);
      render(await HomePage());
      expect(screen.queryByRole("link", { name: "Shop apparel" })).toBeNull();
    } finally {
      vi.mocked(serverFetchPublic).mockImplementation(async () => ({ floors: [] }) as never);
    }
  });

  it("首屏文案：后台配了就整组用配置的，没填的段不显示；没配用内置文案（#1045）", async () => {
    const { serverFetchPublic } = await import("@/lib/api");
    const serveHero = (hero: unknown) =>
      vi.mocked(serverFetchPublic).mockImplementation(async (path: string) => (path.endsWith("/catalog/home") ? { floors: [], hero } : {}) as never);
    try {
      serveHero({ eyebrow: "日常好物", titleLine1: "把日子，", titleLine2: "过得更顺手。", ctaLabel: "逛逛在售商品", ctaLink: "/c/kitchen-1" });
      render(await HomePage());
      expect(screen.getByRole("heading", { level: 1, name: "把日子， 过得更顺手。" })).toBeTruthy();
      expect(screen.getByText("日常好物")).toBeTruthy();
      expect(screen.queryByTestId("hero-body")).toBeNull();
      expect(screen.getByRole("link", { name: "逛逛在售商品" }).getAttribute("href")).toBe("/c/kitchen-1");
      cleanup();
      // 只有标题、链接不合规：按钮回到内置文字与默认去处
      serveHero({ titleLine1: "只有一行", ctaLink: "javascript:alert(1)" });
      render(await HomePage());
      expect(screen.getByRole("heading", { level: 1, name: "只有一行" })).toBeTruthy();
      expect(screen.getByRole("link", { name: "Shop new arrivals" }).getAttribute("href")).toBe("/c");
      cleanup();
      // 没有标题的配置当作没配
      serveHero({ body: "x" });
      render(await HomePage());
      expect(screen.getByRole("heading", { level: 1, name: "Always exploring. Making your world better." })).toBeTruthy();
      expect(screen.getByTestId("hero-body")).toBeTruthy();
    } finally {
      vi.mocked(serverFetchPublic).mockImplementation(async () => ({ floors: [] }) as never);
    }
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

  it("根布局错误兜底页：自带 html / body、不依赖文案 Provider，可重试并带参考编号（review 2026-12-19）", () => {
    const reset = vi.fn();
    const error = Object.assign(new Error("boom"), { digest: "d-123" });
    const html = renderToStaticMarkup(<GlobalError error={error} reset={reset} />);
    expect(html).toMatch(/^<html lang="en-US"><head><title>Something went wrong<\/title><\/head><body/);
    expect(html).toContain("Reference: d-123");
    // 不展示错误原文与堆栈
    expect(html).not.toContain("boom");
    expect(html).toContain('<a href="/"');
    // 组件自己渲染 <html>，不挂进测试容器：直接在元素树里找到“重试”按钮并触发
    const find = (node: unknown): ReactElement<{ onClick: () => void }> | undefined => {
      if (Array.isArray(node)) return node.map(find).find(Boolean);
      if (!isValidElement<{ children?: unknown; onClick?: () => void }>(node)) return undefined;
      if (node.type === "button") return node as ReactElement<{ onClick: () => void }>;
      return find(node.props.children);
    };
    find(GlobalError({ error, reset }))!.props.onClick();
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
