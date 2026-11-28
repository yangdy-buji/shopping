import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import BioHandlePage from "./[handle]/page";
import BioPage, { generateMetadata } from "./page";
import { liveEntries } from "@/lib/bio";
import { ApiError } from "@yuanyuan/api-client";

const fetched = vi.hoisted(() => ({ fn: vi.fn() }));
vi.mock("@/lib/api", () => ({ serverFetchPublic: fetched.fn }));

const future = new Date(Date.now() + 86_400_000).toISOString();
const past = new Date(Date.now() - 60_000).toISOString();

describe("link-in-bio 页（平台 SPI G4）", () => {
  beforeEach(() => {
    fetched.fn.mockReset();
  });
  afterEach(cleanup);

  it("每个条目链接到后端给的追踪短链，带缓存 5 分钟", async () => {
    fetched.fn.mockResolvedValue({
      handle: null,
      displayName: null,
      entries: [
        { entryId: "1", title: "Bladeless Neck Fan", url: "https://go.vsmall.cc/Ab3dE9", imageUrl: "https://static.vsmall.cc/assets/a.png", endsAt: future },
        { entryId: "2", title: "Shop all fans", url: "https://go.vsmall.cc/Zz9yX1" },
      ],
    });
    render(await BioPage());
    expect(screen.getByRole("link", { name: "Bladeless Neck Fan" }).getAttribute("href")).toBe("https://go.vsmall.cc/Ab3dE9");
    expect(screen.getByRole("link", { name: "Shop all fans" }).getAttribute("href")).toBe("https://go.vsmall.cc/Zz9yX1");
    expect(screen.getByRole("heading", { level: 1, name: "Shop our posts" })).toBeTruthy();
    const [path, options] = fetched.fn.mock.calls[0];
    expect(path).toBe("/api/buyer/v1/growth/bio");
    expect(options.next.revalidate).toBe(300);
    expect((await generateMetadata()).title).toBe("Shop our posts");
  });

  it("按账号名取数据并显示账号名；已过下线时间的条目不显示（页面有缓存）", async () => {
    fetched.fn.mockResolvedValue({
      handle: "vsmall",
      displayName: "VSmall",
      entries: [
        { entryId: "1", title: "Old deal", url: "https://go.vsmall.cc/Old001", endsAt: past },
        { entryId: "2", title: "New arrival", url: "https://go.vsmall.cc/New001", endsAt: future },
      ],
    });
    render(await BioHandlePage({ params: Promise.resolve({ handle: "%40vsmall" }) }));
    expect(fetched.fn.mock.calls[0][0]).toBe("/api/buyer/v1/growth/bio/%40vsmall");
    expect(screen.getByRole("heading", { level: 1, name: "VSmall" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Old deal" })).toBeNull();
    expect(screen.getByRole("link", { name: "New arrival" })).toBeTruthy();
  });

  it("不存在的账号名（后端 404）：出 404 页，不渲染以该名字为标题的空壳页", async () => {
    fetched.fn.mockImplementation(() =>
      Promise.reject(new ApiError(404, { code: "COMMON_NOT_FOUND", message: "not found" })),
    );
    await expect(BioHandlePage({ params: Promise.resolve({ handle: "no-such-shop" }) })).rejects.toThrow(/NEXT_HTTP_ERROR_FALLBACK;404|NEXT_NOT_FOUND/);
  });

  it("后端不可用时显示空状态，不报错", async () => {
    fetched.fn.mockImplementation(() => Promise.reject(new Error("ECONNREFUSED")));
    render(await BioPage());
    expect(screen.getByRole("status").textContent).toMatch(/No links right now/);
    expect(screen.queryAllByRole("link")).toHaveLength(0);
  });

  it("只保留 http(s) 链接", () => {
    expect(
      liveEntries({ entries: [{ entryId: "1", title: "x", url: "javascript:alert(1)" }, { entryId: "2", title: "y", url: "https://go.vsmall.cc/A1" }] } as never).map((e) => e.entryId),
    ).toEqual(["2"]);
  });
});
