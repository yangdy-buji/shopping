import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { serverFetchPublic } from "@/lib/api";
import { merchantFeedResponse } from "@/lib/merchant-feed";
import { sitemapResponse } from "@/lib/sitemap";
import robots from "./robots";
import SearchPage from "./search/page";

vi.mock("@/lib/api", () => ({ serverFetchPublic: vi.fn() }));
const redirect = vi.hoisted(() =>
  vi.fn((url: string) => {
    throw new Error(`NEXT_REDIRECT ${url}`);
  }),
);
vi.mock("next/navigation", async (original) => ({ ...(await original<object>()), redirect }));
const fetchPublic = vi.mocked(serverFetchPublic);

const item = { productId: "91", familyId: "9", slug: "steel-mug", title: "Steel Mug", inStock: true };
const page = (q: string) => ({ searchParams: Promise.resolve({ q }) });

describe("搜索运营：买家页面", () => {
  beforeEach(() => {
    fetchPublic.mockReset();
    redirect.mockClear();
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it("搜索词干预跳转：站内路径跳转，其余一律不跳", async () => {
    fetchPublic.mockResolvedValue({ total: 0, items: [], facets: [], redirectUrl: "/c/deals-1" } as never);
    await expect(SearchPage(page("deals"))).rejects.toThrow("NEXT_REDIRECT /c/deals-1");

    fetchPublic.mockResolvedValue({ total: 0, items: [], facets: [], redirectUrl: "//evil.example" } as never);
    render(await SearchPage(page("deals")));
    expect(redirect).toHaveBeenCalledTimes(1);

    // 控制字符与反斜杠：浏览器去掉 tab 后变成 //evil.example
    for (const url of ["/\t/evil.example", "/\\evil.example", "/.//evil.example"]) {
      cleanup();
      fetchPublic.mockResolvedValue({ total: 0, items: [], facets: [], redirectUrl: url } as never);
      render(await SearchPage(page("deals")));
    }
    expect(redirect).toHaveBeenCalledTimes(1);
  });

  it("降级结果给出提示；正常结果没有提示", async () => {
    fetchPublic.mockResolvedValue({ total: 1, items: [item], facets: [], degraded: true } as never);
    render(await SearchPage(page("mug")));
    expect(screen.getByRole("status").textContent).toContain("Results may be incomplete");
    cleanup();
    fetchPublic.mockResolvedValue({ total: 1, items: [item], facets: [] } as never);
    render(await SearchPage(page("mug")));
    expect(screen.queryByText(/Results may be incomplete/)).toBeNull();
  });

  it("点击结果发一次匿名计数，不带 Cookie", async () => {
    const beacon = vi.fn(() => Promise.resolve(new Response(null, { status: 204 })));
    vi.stubGlobal("fetch", beacon);
    fetchPublic.mockResolvedValue({ total: 1, items: [item], facets: [] } as never);
    render(await SearchPage(page("steel mug")));
    const link = screen.getAllByRole("link").find((a) => a.getAttribute("href")?.startsWith("/p/")) as HTMLElement;
    link.addEventListener("click", (e) => e.preventDefault());
    fireEvent.click(link);
    fireEvent.click(link);
    expect(beacon).toHaveBeenCalledTimes(1);
    expect(beacon).toHaveBeenCalledWith("/api/buyer/v1/catalog/search/click?q=steel+mug", { keepalive: true, credentials: "omit" });
  });

  it("robots 的 Sitemap 行取运行时 SITE_URL，保留 Disallow", () => {
    vi.stubEnv("SITE_URL", "https://www.example.test/");
    const r = robots();
    expect(r.sitemap).toBe("https://www.example.test/sitemap.xml");
    expect(r.rules).toMatchObject({ userAgent: "*", disallow: ["/checkout", "/cart", "/account", "/orders"] });
  });

  it("sitemap 回源：名字白名单、404 与后端不可用", async () => {
    const backend = vi.fn();
    vi.stubGlobal("fetch", backend);
    expect((await sitemapResponse("../secret")).status).toBe(404);
    expect(backend).not.toHaveBeenCalled();

    backend.mockResolvedValueOnce(new Response("<sitemapindex/>", { status: 200 }));
    const ok = await sitemapResponse("index");
    expect(ok.status).toBe(200);
    expect(ok.headers.get("Content-Type")).toContain("application/xml");
    expect(await ok.text()).toBe("<sitemapindex/>");

    backend.mockResolvedValueOnce(new Response(null, { status: 404 }));
    expect((await sitemapResponse("products-2")).status).toBe(404);
    backend.mockResolvedValueOnce(new Response(null, { status: 500 }));
    expect((await sitemapResponse("pages")).status).toBe(503);
    backend.mockRejectedValueOnce(new Error("down"));
    expect((await sitemapResponse("categories")).status).toBe(503);
  });

  it("商品 feed 回源：只发布 google-merchant.xml，404 与后端不可用", async () => {
    const backend = vi.fn();
    vi.stubGlobal("fetch", backend);
    expect((await merchantFeedResponse("../secret.xml")).status).toBe(404);
    expect((await merchantFeedResponse("pinterest.xml")).status).toBe(404);
    expect(backend).not.toHaveBeenCalled();

    backend.mockResolvedValueOnce(new Response("<rss/>", { status: 200 }));
    const ok = await merchantFeedResponse("google-merchant.xml");
    expect(ok.status).toBe(200);
    expect(ok.headers.get("Content-Type")).toContain("application/xml");
    expect(await ok.text()).toBe("<rss/>");
    expect(backend).toHaveBeenCalledWith(
      "http://localhost:8080/api/buyer/v1/catalog/feeds/google-merchant.xml",
      { cache: "no-store" },
    );

    // 开关关闭：后端 404 原样返回
    backend.mockResolvedValueOnce(new Response(null, { status: 404 }));
    expect((await merchantFeedResponse("google-merchant.xml")).status).toBe(404);
    backend.mockRejectedValueOnce(new Error("down"));
    expect((await merchantFeedResponse("google-merchant.xml")).status).toBe(503);
  });
});
