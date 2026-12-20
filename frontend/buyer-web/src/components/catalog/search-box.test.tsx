import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { addSearchHistory, clearSearchHistory, readSearchHistory } from "@/lib/search-history";
import { SearchBox } from "./search-box";

// 站内跳转：测试改这两个值后重新渲染，模拟路径 / 查询词变化
const nav = { pathname: "/", search: "" };
vi.mock("next/navigation", () => ({
  usePathname: () => nav.pathname,
  useSearchParams: () => new URLSearchParams(nav.search),
}));

function respond(body: unknown, ok = true) {
  return Promise.resolve({ ok, json: () => Promise.resolve(body) } as Response);
}

describe("搜索框联想", () => {
  const fetchMock = vi.fn();
  const assign = vi.fn();

  beforeEach(() => {
    vi.stubGlobal("fetch", fetchMock);
    Object.defineProperty(window, "location", { value: { assign }, configurable: true, writable: true });
    fetchMock.mockReset();
    assign.mockReset();
    nav.pathname = "/";
    nav.search = "";
    window.localStorage.clear();
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const box = () => screen.getByRole("combobox", { name: "Search products" });

  it("没有脚本时也可提交：是指向 /search 的 GET 表单", () => {
    render(<SearchBox defaultValue="mug" />);
    const form = screen.getByRole("search") as HTMLFormElement;
    expect(form.getAttribute("action")).toBe("/search");
    expect(form.getAttribute("method")).toBe("get");
    expect((box() as HTMLInputElement).name).toBe("q");
    expect((box() as HTMLInputElement).value).toBe("mug");
  });

  it("输入后防抖请求联想，显示可直达类目，上下键选择、回车进入", async () => {
    fetchMock.mockImplementation((url: string) => {
      expect(url).toContain("/api/buyer/v1/catalog/search/suggest?q=mu");
      return respond({
        items: [{ text: "Mugs", targetCategoryId: "7", targetCategoryName: "Kitchen" }, { text: "Mug 20oz" }],
      });
    });
    render(<SearchBox />);
    fireEvent.change(box(), { target: { value: "m" } });
    fireEvent.change(box(), { target: { value: "mu" } });
    await screen.findByText("Mugs");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(screen.getByText("in Kitchen")).toBeTruthy();
    expect(box().getAttribute("aria-expanded")).toBe("true");

    fireEvent.keyDown(box(), { key: "ArrowDown" });
    expect(box().getAttribute("aria-activedescendant")).toBeTruthy();
    expect(screen.getAllByRole("option")[0].getAttribute("aria-selected")).toBe("true");
    fireEvent.keyDown(box(), { key: "Enter" });
    expect(assign).toHaveBeenCalledWith("/search?q=Mugs&category=7");
    expect(readSearchHistory()).toEqual(["Mugs"]);
  });

  it("Esc 关闭；过期响应被丢弃", async () => {
    let resolveFirst: (v: Response) => void = () => undefined;
    fetchMock
      .mockImplementationOnce(() => new Promise<Response>((r) => (resolveFirst = r)))
      .mockImplementationOnce(() => respond({ items: [{ text: "Second" }] }));
    render(<SearchBox />);
    fireEvent.change(box(), { target: { value: "a" } });
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    fireEvent.change(box(), { target: { value: "ab" } });
    await screen.findByText("Second");
    await act(async () => {
      resolveFirst({ ok: true, json: () => Promise.resolve({ items: [{ text: "First" }] }) } as Response);
    });
    expect(screen.queryByText("First")).toBeNull();
    fireEvent.keyDown(box(), { key: "Escape" });
    expect(box().getAttribute("aria-expanded")).toBe("false");
  });

  it("聚焦且未输入时显示本地历史与热搜，可清除历史", async () => {
    addSearchHistory("kettle");
    fetchMock.mockImplementation(() => respond(["Kettle", "Air Fryer"]));
    render(<SearchBox />);
    fireEvent.focus(box());
    await screen.findByText("Air Fryer");
    expect(screen.getByText("Recent")).toBeTruthy();
    expect(screen.getByText("Popular")).toBeTruthy();
    // 与历史重复的热搜只显示一次
    expect(screen.getAllByRole("option")).toHaveLength(2);
    fireEvent.click(screen.getByRole("button", { name: "Clear recent searches" }));
    expect(readSearchHistory()).toEqual([]);
    expect(screen.queryByText("kettle")).toBeNull();
  });

  it("联想接口失败时不显示下拉，不影响提交", async () => {
    fetchMock.mockImplementation(() => Promise.reject(new Error("down")));
    render(<SearchBox />);
    fireEvent.change(box(), { target: { value: "mu" } });
    await waitFor(() => expect(fetchMock).toHaveBeenCalled());
    expect(box().getAttribute("aria-expanded")).toBe("false");
  });

  it("本地存储不可用时历史读写不抛异常", () => {
    const spy = vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    const setSpy = vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    expect(readSearchHistory()).toEqual([]);
    expect(() => addSearchHistory("x")).not.toThrow();
    spy.mockRestore();
    setSpy.mockRestore();
    expect(() => clearSearchHistory()).not.toThrow();
  });
  it("搜索结果页保留查询词", () => {
    Object.defineProperty(window, "location", {
      value: { assign, pathname: "/search", search: "?q=ceramic+mug" },
      configurable: true,
      writable: true,
    });
    render(<SearchBox />);
    expect((box() as HTMLInputElement).value).toBe("ceramic mug");
  });

  it("站内跳转后丢掉上一页输入的词：输入框回到地址栏里的词（review 2026-12-19）", async () => {
    const at = (pathname: string, search: string) => {
      nav.pathname = pathname;
      nav.search = search;
      Object.defineProperty(window, "location", { value: { assign, pathname, search }, configurable: true, writable: true });
    };
    fetchMock.mockImplementation(() => respond({ items: [] }));
    at("/search", "?q=mug");
    const { rerender } = render(<SearchBox />);
    expect((box() as HTMLInputElement).value).toBe("mug");
    fireEvent.change(box(), { target: { value: "lamp" } });
    expect((box() as HTMLInputElement).value).toBe("lamp");
    // 同一页重新渲染：输入中的词保留
    rerender(<SearchBox />);
    expect((box() as HTMLInputElement).value).toBe("lamp");
    // 跳到商品页：不再带着旧词
    at("/p/item-1", "");
    rerender(<SearchBox />);
    await waitFor(() => expect((box() as HTMLInputElement).value).toBe(""));
    expect(box().getAttribute("aria-expanded")).toBe("false");
    // 回到搜索结果页（只有查询词不同也算跳转）：显示地址栏里的词
    fireEvent.change(box(), { target: { value: "desk" } });
    at("/search", "?q=chair");
    rerender(<SearchBox />);
    await waitFor(() => expect((box() as HTMLInputElement).value).toBe("chair"));
    fireEvent.change(box(), { target: { value: "chairs" } });
    at("/search", "?q=sofa");
    rerender(<SearchBox />);
    await waitFor(() => expect((box() as HTMLInputElement).value).toBe("sofa"));
  });

  it("没有联想时按输入列出匹配的最近搜索", async () => {
    addSearchHistory("towel");
    addSearchHistory("ceramic mug");
    fetchMock.mockImplementation(() => respond({ items: [] }));
    render(<SearchBox />);
    fireEvent.change(box(), { target: { value: "cer" } });
    await screen.findByText("ceramic mug");
    expect(screen.queryByText("towel")).toBeNull();
    expect(screen.getAllByRole("option")).toHaveLength(1);
  });
});
