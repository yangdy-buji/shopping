import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { HomeConfigPage, toFormValues, toLocalInput, toRequest } from "./HomeConfigPage";

const floors = [
  {
    id: "1",
    page: "HOME",
    type: "BANNER",
    title: "Hero",
    content: { items: [{ image: "https://img/b.jpg", alt: "Fall sale", link: "/c/kitchen-1" }] },
    sort: 10,
    status: "PUBLISHED",
    version: 2,
  },
  {
    id: "2",
    page: "HOME",
    type: "PRODUCT_LIST",
    title: "Top picks",
    content: { productIds: ["91"] },
    sort: 20,
    status: "DRAFT",
    version: 0,
    startAt: "2026-11-20T08:00:00Z",
  },
];

describe("首页配置", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列表、发布、下线与调整顺序", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors/2/publish", status: 204 },
      { method: "POST", path: "/api/admin/v1/cms/home/floors/1/offline", status: 204 },
      { method: "PUT", path: "/api/admin/v1/cms/home/floors/order", status: 204 },
      { path: "/api/admin/v1/cms/home/floors", body: floors },
    );
    renderPage(<HomeConfigPage />);
    expect(await screen.findByText("Top picks")).toBeTruthy();
    expect(screen.getByText("已发布")).toBeTruthy();
    expect(screen.getByText("草稿")).toBeTruthy();
    expect(screen.getByText("长期")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: /发\s*布/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/2/publish"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/2/publish"))!.body).toEqual({ version: 0 });

    fireEvent.click(screen.getAllByRole("button", { name: /下\s*线/ })[0]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/1/offline"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/1/offline"))!.body).toEqual({ version: 2 });

    fireEvent.click(screen.getByRole("button", { name: "下移 Hero" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ page: "HOME", floorIds: ["2", "1"] });
    expect((screen.getByRole("button", { name: "上移 Hero" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("新建 Banner 楼层", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors", status: 201, body: { ...floors[0], id: "9", status: "DRAFT" } },
      { path: "/api/admin/v1/cms/home/floors", body: [] },
    );
    renderPage(<HomeConfigPage />);
    fireEvent.click(await screen.findByRole("button", { name: "新建楼层" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("标题"), { target: { value: "Hero" } });
    fireEvent.change(within(dialog).getByLabelText("图片 1"), { target: { value: "https://img/b.jpg" } });
    fireEvent.change(within(dialog).getByLabelText("替代文字 1"), { target: { value: "Fall sale" } });
    fireEvent.change(within(dialog).getByLabelText("链接 1"), { target: { value: "/c/kitchen-1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({
      page: "HOME",
      type: "BANNER",
      title: "Hero",
      content: { items: [{ image: "https://img/b.jpg", alt: "Fall sale", link: "/c/kitchen-1" }] },
    });
  });

  it("编辑商品楼层带 version；保存失败提示后端文案", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/cms/home/floors/2", status: 409, body: { code: "COMMON_CONFLICT", message: "The resource was modified." } },
      { path: "/api/admin/v1/cms/home/floors", body: floors },
    );
    renderPage(<HomeConfigPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /编\s*辑/ }))[1]);
    const dialog = await screen.findByRole("dialog");
    expect(within(dialog).getByText("指定商品")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const body = calls.find((c) => c.method === "PUT")!.body as { version: number; content: unknown; startAt: string };
    expect(body.version).toBe(0);
    expect(body.content).toEqual({ productIds: ["91"] });
    expect(body.startAt).toBe("2026-11-20T08:00:00.000Z");
    expect(await screen.findByText("The resource was modified.")).toBeTruthy();
  });

  it("预览按时刻展示楼层", async () => {
    serve(
      {
        path: "/api/admin/v1/cms/home/preview",
        body: {
          page: "HOME",
          floors: [
            { id: "1", type: "BANNER", title: "Hero", banners: [{ alt: "Fall sale" }] },
            { id: "2", type: "PRODUCT_LIST", title: "Top picks", items: [{ productId: "91", title: "Steel Mug", minPrice: { amount: "12.00", currency: "USD" } }] },
            { id: "3", type: "CATEGORY_ENTRY", categoryNames: ["Drinkware"] },
          ],
        },
      },
      { path: "/api/admin/v1/cms/home/floors", body: floors },
    );
    renderPage(<HomeConfigPage />);
    fireEvent.click(await screen.findByRole("button", { name: /预\s*览/ }));
    expect(await screen.findByText("Steel Mug $12.00")).toBeTruthy();
    expect(screen.getByText("Banner：Hero")).toBeTruthy();
    expect(screen.getByText("Drinkware")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("预览时刻"), { target: { value: "2026-12-01T10:00" } });
    await waitFor(() => expect(calls.some((c) => c.path.includes("preview?page=HOME&at="))).toBe(true));
  });
});

describe("楼层表单转换", () => {
  it("按类型生成 content", () => {
    expect(toRequest({ type: "CATEGORY_ENTRY", categoryIds: ["11", "12"] }).content).toEqual({ categoryIds: ["11", "12"] });
    expect(toRequest({ type: "PRODUCT_LIST", productMode: "query", keyword: "mug", categoryId: "11", sort: "NEWEST", limit: 8 }).content).toEqual({
      query: { keyword: "mug", categoryId: "11", sort: "NEWEST" },
      limit: 8,
    });
    expect(toRequest({ type: "PRODUCT_LIST", productMode: "query" }).content).toEqual({ query: { sort: "RELEVANCE" }, limit: 12 });
    expect(toRequest({ type: "PRODUCT_LIST" }).content).toEqual({ productIds: [] });
    expect(toRequest({ type: "RECENTLY_VIEWED", title: "" })).toMatchObject({ content: {}, title: undefined });
    expect(toRequest({ type: "BANNER", banners: [{ image: "https://i", alt: "a" }] }, 3)).toMatchObject({
      content: { items: [{ image: "https://i", alt: "a" }] },
      version: 3,
    });
  });

  it("从楼层还原表单值", () => {
    const v = toFormValues({ type: "PRODUCT_LIST", content: { query: { keyword: "mug", sort: "SALES" }, limit: 4 } });
    expect(v).toMatchObject({ productMode: "query", keyword: "mug", sort: "SALES", limit: 4 });
    expect(toFormValues({ content: {} })).toMatchObject({ type: "BANNER", productMode: "ids", sort: "RELEVANCE", limit: 12 });
    expect(toLocalInput(undefined)).toBeUndefined();
    expect(toLocalInput("2026-11-20T08:00:00Z")).toMatch(/^2026-11-2\dT\d\d:\d\d$/);
  });
});
