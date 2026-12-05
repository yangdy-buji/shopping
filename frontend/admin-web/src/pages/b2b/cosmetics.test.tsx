import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { ListingEditor } from "./ListingEditor";

// b2b-#44：成分、可选款式、详情长图随保存原样带回；内部贸易信息只给 b2b:cost。
const B = "/api/admin/v1/b2b";
const bi = (en = "", zh = "") => ({ en, zh });
const list = (en: string[] = [], zh: string[] = []) => ({ en, zh });
const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Lead", permissions } });
const category = { id: "11", version: 2, slug: "cosmetics", name: bi("Cosmetics", "化妆品"), intro: bi("Lip care", "唇部护理"), sort: 1, enabled: true, categoryIds: ["701"] };
const listing = {
  id: "5",
  version: 3,
  familyId: "900",
  refNo: "MB-001",
  slug: "honey-lip-balm",
  categoryId: "11",
  sort: 0,
  status: "DRAFT",
  content: {
    title: bi("Honey lip balm", "蜂蜜润唇膏"),
    shortText: bi("Short", "简述"),
    description: bi("Long", "详情"),
    badge: bi(),
    highlights: list(),
    tags: list(),
    useCases: bi(),
    specs: [],
    customization: bi(),
    customOptions: list(),
    packaging: list(),
    moq: bi(),
    sample: bi(),
    leadTime: bi(),
    documents: bi(),
    moqQty: 5000,
  },
  media: [{ objectKey: "product/b2b-import/main.png", alt: bi("Front", "正面") }],
};

const cosmetic = {
  ...listing,
  productIds: ["901", "902"],
  content: {
    ...listing.content,
    ingredients: bi("Petrolatum, Beeswax", "凡士林、蜂蜡"),
    variants: [
      { productId: "901", name: bi("Rose", "玫瑰"), code: "6971234567890", imageKey: "product/b2b-import/rose.png" },
      { productId: "902", name: bi("Peach", "蜜桃"), code: "", imageKey: "" },
    ],
    detailImages: [{ objectKey: "product/b2b-import/d1.png", alt: bi("Detail 1", "详情图 1") }],
  },
  contentImageUrls: { "product/b2b-import/rose.png": "https://img.test/rose.png", "product/b2b-import/d1.png": "https://img.test/d1.png" },
};

const trade = [
  { productId: "901", productTitle: "Rose balm", gtin: "6971234567890", floorPrice: "1.37", currency: "USD", incoterm: "EXW", moqQty: 5000, sourceRef: "Manuka Bee!R12", raw: { inner_qty: "24" }, version: 1 },
  { productId: "902", productTitle: "Peach balm", gtin: null, floorPrice: null, currency: null, incoterm: null, moqQty: null, sourceRef: null, raw: null, version: null },
];

const routes = (perms: string[]) => [
  session(perms),
  { method: "PUT" as const, path: `${B}/listings/5/trade/902`, body: trade },
  { method: "PUT" as const, path: `${B}/listings/5`, body: { ...cosmetic, version: 4 } },
  { path: `${B}/listings/5/trade`, body: trade },
  { path: `${B}/listings/5/check`, body: { ok: true, reasons: [] } },
  { path: `${B}/listings/5`, body: cosmetic },
  { path: `${B}/categories`, body: [category] },
];

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("化妆品规格表字段（b2b-#44）", () => {
  it("成分、可选款式、详情长图显示出来，保存时原样带回（改了款式名也带上）", async () => {
    serve(...routes(["b2b:listing"]));
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(((await screen.findByLabelText("成分表（English）")) as HTMLTextAreaElement).value).toBe("Petrolatum, Beeswax");
    expect((screen.getByLabelText("款式 1 名称（中文）") as HTMLInputElement).value).toBe("玫瑰");
    expect(screen.getByText("条码 6971234567890")).toBeTruthy();
    expect(screen.getByRole("img", { name: "款式 1" }).getAttribute("src")).toBe("https://img.test/rose.png");
    expect(screen.getByRole("img", { name: "详情图 1" }).getAttribute("src")).toBe("https://img.test/d1.png");

    fireEvent.change(screen.getByLabelText("款式 2 名称（English）"), { target: { value: "Peach glow" } });
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const body = calls.find((c) => c.method === "PUT")?.body as { content: Record<string, unknown> };
    expect(body.content.ingredients).toEqual(bi("Petrolatum, Beeswax", "凡士林、蜂蜡"));
    expect(body.content.variants).toEqual([
      { productId: "901", name: bi("Rose", "玫瑰"), code: "6971234567890", imageKey: "product/b2b-import/rose.png" },
      { productId: "902", name: bi("Peach glow", "蜜桃"), code: "", imageKey: "" },
    ]);
    expect(body.content.detailImages).toEqual([{ objectKey: "product/b2b-import/d1.png", alt: bi("Detail 1", "详情图 1") }]);
  });

  it("没有 b2b:cost：看不到内部贸易信息，也不请求底价接口", async () => {
    serve(...routes(["b2b:listing"]));
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    await screen.findByLabelText("成分表（English）");
    expect(screen.queryByText("内部贸易信息")).toBeNull();
    expect(calls.some((c) => c.path.includes("/trade"))).toBe(false);
  });

  it("有 b2b:cost：显示各产品底价，补填底价带币种与版本", async () => {
    serve(...routes(["b2b:listing", "b2b:cost"]));
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(await screen.findByText("内部贸易信息")).toBeTruthy();
    expect(await screen.findByText("1.37 USD")).toBeTruthy();
    const row = screen.getByText("Peach balm（#902）").closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /修\s*改/ }));
    await screen.findByText("修改内部贸易信息：Peach balm");
    const dialog = screen.getAllByRole("dialog").at(-1)!;
    fireEvent.change(within(dialog).getByLabelText("底价"), { target: { value: "2.07" } });
    // 填了底价没填币种：不能保存
    expect((within(dialog).getByRole("button", { name: /保\s*存/ }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("币种"), { target: { value: "usd" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/trade/902"))?.body).toEqual({ floorPrice: "2.07", currency: "USD" }),
    );
  });
});
