import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { HomeConfigPage, toFormValues, toLocalInput, toRequest } from "./HomeConfigPage";
import { AnnouncementCard, announcementState } from "./AnnouncementCard";
import { HeroCard } from "./HeroCard";
import type { FloorItem } from "../../api";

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

describe("顶部公告（#1044）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const announcement: FloorItem = {
    id: "9",
    page: "SITE",
    type: "ANNOUNCEMENT",
    content: { text: "春节期间照常发货", link: "/help/shipping" },
    sort: 10,
    status: "PUBLISHED",
    version: 3,
  };

  it("状态：没配、显示中、未到时间、已过期、已停用", () => {
    const now = new Date("2026-12-23T00:00:00Z");
    expect(announcementState(undefined, now)).toBe("none");
    expect(announcementState(announcement, now)).toBe("showing");
    expect(announcementState({ ...announcement, startAt: "2026-12-24T00:00:00Z" }, now)).toBe("scheduled");
    expect(announcementState({ ...announcement, endAt: "2026-12-22T00:00:00Z" }, now)).toBe("expired");
    expect(announcementState({ ...announcement, status: "OFFLINE" }, now)).toBe("off");
    expect(announcementState({ ...announcement, status: "DRAFT" }, now)).toBe("off");
  });

  it("没配置时提示不显示公告条；填了保存即新建并自动发布", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors/9/publish", status: 204 },
      { method: "POST", path: "/api/admin/v1/cms/home/floors", body: { ...announcement, status: "DRAFT", version: 0 } },
      { path: "/api/admin/v1/cms/home/floors?page=SITE", body: [] },
      { path: "/api/admin/v1/cms/home/floors", body: [] },
    );
    renderPage(<AnnouncementCard />);
    expect(await screen.findByText("未配置，买家站不显示公告条")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "停用公告" })).toBeNull();

    fireEvent.change(screen.getByLabelText("公告文字"), { target: { value: " 春节期间照常发货 " } });
    fireEvent.click(screen.getByRole("button", { name: "保存公告" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/9/publish"))).toBe(true));
    const created = calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/cms/home/floors")!;
    expect(created.body).toEqual({ page: "SITE", type: "ANNOUNCEMENT", content: { text: "春节期间照常发货" } });
    expect(calls.find((c) => c.path.endsWith("/9/publish"))!.body).toEqual({ version: 0 });
  });

  it("已有公告：回填内容，修改按版本保存且不重复发布，可停用", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors/9/offline", status: 204 },
      { method: "PUT", path: "/api/admin/v1/cms/home/floors/9", body: { ...announcement, version: 4 } },
      { path: "/api/admin/v1/cms/home/floors?page=SITE", body: [announcement] },
    );
    renderPage(<AnnouncementCard />);
    expect(await screen.findByText("显示中")).toBeTruthy();
    await waitFor(() => expect((screen.getByLabelText("公告文字") as HTMLInputElement).value).toBe("春节期间照常发货"));
    expect((screen.getByLabelText("链接（可选）") as HTMLInputElement).value).toBe("/help/shipping");

    fireEvent.change(screen.getByLabelText("公告文字"), { target: { value: "年货节满减进行中" } });
    fireEvent.click(screen.getByRole("button", { name: "保存公告" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({
      page: "SITE",
      type: "ANNOUNCEMENT",
      content: { text: "年货节满减进行中", link: "/help/shipping" },
      version: 3,
    });
    expect(calls.some((c) => c.path.endsWith("/publish"))).toBe(false);

    fireEvent.click(screen.getByRole("button", { name: "停用公告" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/9/offline"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/9/offline"))!.body).toEqual({ version: 3 });
  });

  it("首页配置页上方有顶部公告卡片，楼层类型下拉里没有公告", async () => {
    serve({ path: "/api/admin/v1/cms/home/floors", body: [] });
    renderPage(<HomeConfigPage />);
    expect(await screen.findByText("顶部公告")).toBeTruthy();
    expect(await screen.findByText("未配置，买家站不显示公告条")).toBeTruthy();
  });
});

describe("首屏文案（#1045）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("没配置时提示用内置文案；填了保存即新建并自动发布，空的段不提交", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors/12/publish", status: 204 },
      { method: "POST", path: "/api/admin/v1/cms/home/floors", body: { id: "12", page: "SITE", type: "HERO", status: "DRAFT", version: 0 } },
      { path: "/api/admin/v1/cms/home/floors?page=SITE", body: [] },
    );
    renderPage(<HeroCard />);
    expect(await screen.findByText("未配置，买家站用内置文案")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("标题第一行"), { target: { value: " 把日子， " } });
    fireEvent.change(screen.getByLabelText("按钮链接"), { target: { value: "/c" } });
    fireEvent.click(screen.getByRole("button", { name: "保存首屏文案" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/12/publish"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/cms/home/floors")!.body).toEqual({
      page: "SITE",
      type: "HERO",
      content: { titleLine1: "把日子，", ctaLink: "/c" },
    });
  });

  it("已有配置：回填、按版本保存、可停用；同页的公告不受影响", async () => {
    const hero: FloorItem = { id: "12", page: "SITE", type: "HERO", content: { titleLine1: "把日子，", titleLine2: "过得更顺手。" }, status: "PUBLISHED", version: 5 };
    const notice: FloorItem = { id: "9", page: "SITE", type: "ANNOUNCEMENT", content: { text: "公告" }, status: "PUBLISHED", version: 1 };
    serve(
      { method: "POST", path: "/api/admin/v1/cms/home/floors/12/offline", status: 204 },
      { method: "PUT", path: "/api/admin/v1/cms/home/floors/12", body: { ...hero, version: 6 } },
      { path: "/api/admin/v1/cms/home/floors?page=SITE", body: [notice, hero] },
    );
    renderPage(<HeroCard />);
    await waitFor(() => expect((screen.getByLabelText("标题第一行") as HTMLInputElement).value).toBe("把日子，"));
    fireEvent.change(screen.getByLabelText("说明"), { target: { value: "明码标价" } });
    fireEvent.click(screen.getByRole("button", { name: "保存首屏文案" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({
      page: "SITE",
      type: "HERO",
      content: { titleLine1: "把日子，", titleLine2: "过得更顺手。", body: "明码标价" },
      version: 5,
    });
    fireEvent.click(screen.getByRole("button", { name: "停用首屏文案" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/12/offline"))).toBe(true));
    expect(calls.some((c) => c.path.includes("/9/"))).toBe(false);
  });
});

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
