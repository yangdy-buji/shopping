import { ApiError } from "@yuanyuan/api-client";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import HelpArticlePage, { generateMetadata } from "./[slug]/page";
import { helpApi } from "@/lib/help";
import HelpCenterPage from "./page";

const fetched = vi.hoisted(() => ({ fn: vi.fn() }));
vi.mock("@/lib/api", () => ({ serverFetchPublic: fetched.fn }));
const notFound = vi.hoisted(() => vi.fn(() => { throw new Error("NEXT_NOT_FOUND"); }));
vi.mock("next/navigation", () => ({ notFound }));

const params = (slug: string) => ({ params: Promise.resolve({ slug }) });
const article = { slug: "track", title: "Track your order", category: "Orders", body: "See [orders](/orders).", versionNo: 2 };

describe("帮助中心页面", () => {
  beforeEach(() => {
    fetched.fn.mockReset();
  });
  afterEach(cleanup);

  it("目录按分组列出文章，没有文章时指向联系我们", async () => {
    fetched.fn.mockResolvedValue([
      { slug: "track", title: "Track your order", category: "Orders" },
      { slug: "ship", title: "Shipping", category: "Shipping" },
    ]);
    render(await HelpCenterPage());
    expect(screen.getByRole("heading", { level: 2, name: "Orders" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Track your order" }).getAttribute("href")).toBe("/help/track");
    cleanup();

    fetched.fn.mockResolvedValue([]);
    render(await HelpCenterPage());
    expect(screen.getByText(/No articles yet/)).toBeTruthy();
  });

  it("文章页渲染当前版本，标题进 metadata", async () => {
    fetched.fn.mockResolvedValue(article);
    render(await HelpArticlePage(params("track")));
    expect(screen.getByRole("heading", { level: 1, name: "Track your order" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "orders" }).getAttribute("href")).toBe("/orders");
    expect(fetched.fn.mock.calls[0][0]).toBe("/api/buyer/v1/help/articles/track");
    expect((await generateMetadata(params("track"))).title).toBe("Track your order");
  });

  it("不存在或已下线 404；其他错误继续抛出", async () => {
    fetched.fn.mockRejectedValue(new ApiError(404, { code: "CMS_PAGE_NOT_FOUND", message: "x" }));
    await expect(HelpArticlePage(params("gone"))).rejects.toThrow("NEXT_NOT_FOUND");
    expect((await generateMetadata(params("gone"))).title).toBe("Help Center");
  });

  it("后端其他错误继续抛出（走错误页，不当 404）", async () => {
    const down = new ApiError(503, { code: "COMMON_UNAVAILABLE", message: "down" });
    fetched.fn.mockImplementation(() => Promise.reject(down));
    await expect(helpApi.get("track")).rejects.toBe(down);
  });
});
