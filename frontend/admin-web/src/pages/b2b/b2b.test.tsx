import { readFileSync } from "node:fs";
import { join } from "node:path";
import { focusManager } from "@tanstack/react-query";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { BilingualInput } from "./BilingualInput";
import { ListingEditor } from "./ListingEditor";
import { ListingsPage } from "./ListingsPage";
import { PublishPage } from "./PublishPage";
import { B2bCategoriesPage } from "./CategoriesPage";
import { KbPage } from "./KbPage";

// B2B 后台页面测试的共用数据。文件名带 test-utils：文案守护与用例收集都跳过它。
export const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Sales", permissions } });
export const SALES = ["b2b:listing"];
export const LEAD = ["b2b:listing", "b2b:kb", "b2b:publish", "product:offer"];

export const category = {
  id: "11",
  version: 2,
  slug: "drinkware",
  name: { en: "Drinkware", zh: "水杯" },
  intro: { en: "Mugs and bottles", zh: "杯子与水瓶" },
  coverKey: "public/b2b/cover.jpg",
  coverAlt: { en: "Cover", zh: "封面" },
  sort: 1,
  enabled: true,
  categoryIds: ["701", "702"],
};

const bi = (en = "", zh = "") => ({ en, zh });
const list = (en: string[] = [], zh: string[] = []) => ({ en, zh });

export const listing = {
  id: "5",
  version: 3,
  familyId: "900",
  productIds: ["901"],
  refNo: "MUG-001",
  slug: "ceramic-mug",
  categoryId: "11",
  sort: 0,
  status: "DRAFT",
  content: {
    title: bi("Ceramic mug", "陶瓷马克杯"),
    shortText: bi("Short", "简述"),
    description: bi("Long description", ""),
    badge: bi(),
    highlights: list(["Dishwasher safe"], ["可进洗碗机"]),
    tags: list(),
    useCases: bi(),
    specs: [{ name: bi("Capacity", "容量"), value: bi("350 ml", "350 毫升") }],
    customization: bi(),
    customOptions: list(),
    packaging: list(["Gift box"], ["礼盒"]),
    moq: bi(),
    sample: bi(),
    leadTime: bi(),
    documents: bi(),
    moqQty: 100,
  },
  media: [{ objectKey: "public/b2b/a.jpg", alt: bi("Front", "正面") }],
};

export const publishStatus = (over: Record<string, unknown> = {}) => ({
  enabled: true,
  configured: true,
  dirty: false,
  forced: false,
  rolledBack: false,
  liveVersion: "20261201T000000Z-aaaaaaaa",
  current: null,
  last: null,
  ...over,
});

export const run = (over: Record<string, unknown> = {}) => ({
  id: "1",
  catalogVersion: "20261201T000000Z-aaaaaaaa",
  status: "LIVE",
  trigger: "MANUAL",
  requestedAt: "2026-12-01T00:00:00Z",
  liveAt: "2026-12-01T00:05:00Z",
  ...over,
});

const B = "/api/admin/v1/b2b";
const notReady = { ok: false, reasons: [{ key: "B2B_LISTING_NOT_PUBLISHABLE.DESCRIPTION_ZH", text: "中文描述未填写" }, { key: "B2B_LISTING_NOT_PUBLISHABLE.COVER", text: "还没有展示图" }] };

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("BilingualInput", () => {
  it("中英文并排；缺一边显示待补，两边都有不显示", () => {
    const { rerender } = render(<BilingualInput label="标题" value={{ en: "Mug", zh: "" }} />);
    expect(screen.getByLabelText("标题（中文）")).toBeTruthy();
    expect(screen.getByLabelText("标题（English）")).toBeTruthy();
    expect(screen.getAllByText("待补")).toHaveLength(1);
    expect(screen.getByLabelText("标题（中文）").getAttribute("aria-describedby")).toBe(screen.getByText("待补").id);
    rerender(<BilingualInput label="标题" value={{ en: "Mug", zh: "杯" }} />);
    expect(screen.queryByText("待补")).toBeNull();
  });

  it("输入时回传整个 {en, zh}", () => {
    const onChange = vi.fn();
    render(<BilingualInput label="标题" value={{ en: "Mug", zh: "" }} onChange={onChange} />);
    fireEvent.change(screen.getByLabelText("标题（中文）"), { target: { value: "杯" } });
    expect(onChange).toHaveBeenCalledWith({ en: "Mug", zh: "杯" });
  });
});

describe("ListingEditor", () => {
  const base = (...extra: Parameters<typeof serve>) =>
    serve(
      session(SALES),
      ...extra,
      { path: `${B}/listings/5/check`, body: notReady },
      { path: `${B}/listings/5`, body: listing },
      { path: `${B}/categories`, body: [category] },
    );

  it("发布判定不通过：发布按钮置灰并逐条列出原因", async () => {
    base();
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(await screen.findByText("中文描述未填写")).toBeTruthy();
    expect(screen.getByText("还没有展示图")).toBeTruthy();
    expect((screen.getByRole("button", { name: /发\s*布$/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("判定通过：发布带当前版本号", async () => {
    serve(
      session(SALES),
      { method: "POST", path: `${B}/listings/5/publish`, body: { ...listing, status: "PUBLISHED", version: 4 } },
      { path: `${B}/listings/5/check`, body: { ok: true, reasons: [] } },
      { path: `${B}/listings/5`, body: listing },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    const btn = await screen.findByRole("button", { name: /发\s*布$/ });
    await waitFor(() => expect((btn as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(btn);
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/listings/5/publish"))?.body).toEqual({ version: 3 }));
  });

  it("版本冲突：提示内容已被他人修改，保留本地输入", async () => {
    base({ method: "PUT", path: `${B}/listings/5`, status: 409, body: { code: "B2B_CONFLICT", message: "This was changed by someone else. Reload and try again." } });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    const title = await screen.findByLabelText("标题（中文）");
    fireEvent.change(title, { target: { value: "我改的标题" } });
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    expect(await screen.findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
    expect((screen.getByLabelText("标题（中文）") as HTMLInputElement).value).toBe("我改的标题");
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ version: 3, refNo: "MUG-001", familyId: "900" });
  });

  it("已发布内容保存被拒（422 不能发布）：显示后端给的原因，不吞掉", async () => {
    serve(
      session(SALES),
      { method: "PUT", path: `${B}/listings/5`, status: 422, body: { code: "B2B_LISTING_NOT_PUBLISHABLE", message: "x", details: { reasons: [{ key: "B2B_LISTING_NOT_PUBLISHABLE.COVER", text: "首图不能删" }] } } },
      { path: `${B}/listings/5/check`, body: { ok: true, reasons: [] } },
      { path: `${B}/listings/5`, body: { ...listing, status: "PUBLISHED" } },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "改了" } });
    fireEvent.click(screen.getByRole("button", { name: /保存修改/ }));
    expect(await screen.findByText("首图不能删")).toBeTruthy();
  });

  it("包装是中英文双语列表，规格两种语言都要填", async () => {
    base();
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(await screen.findByLabelText("包装（中文，每行一条）")).toBeTruthy();
    expect((screen.getByLabelText("包装（English，每行一条）") as HTMLTextAreaElement).value).toBe("Gift box");
    expect(screen.getByLabelText("规格 1 名称（中文）")).toBeTruthy();
    expect(screen.getByLabelText("规格 1 值（English）")).toBeTruthy();
  });

  it("本地校验长度上限：标题超过 120 不发请求", async () => {
    base();
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    fireEvent.change(await screen.findByLabelText("标题（English）"), { target: { value: "x".repeat(121) } });
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    expect(await screen.findByText(/不超过 120/)).toBeTruthy();
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });

  it("新建：没有产品库权限时只能同表单新建产品（不出现选款）", async () => {
    serve(session(SALES), { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor onClose={() => {}} />);
    expect(await screen.findByLabelText("产品标题（英文）")).toBeTruthy();
    expect(screen.queryByText("从产品库选款")).toBeNull();
  });

  it("新建：有产品库权限时可选择从产品库选款", async () => {
    serve(
      session(LEAD),
      { path: "/api/admin/v1/product-library/products", body: { items: [{ productId: "901", familyId: "900", title: "Mug", status: "ACTIVE" }], total: 1 } },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor onClose={() => {}} />);
    expect(await screen.findByText("从产品库选款")).toBeTruthy();
  });

  it("已发布内容可下架：原因必填", async () => {
    serve(
      session(SALES),
      { method: "POST", path: `${B}/listings/5/unpublish`, body: { ...listing, status: "UNPUBLISHED" } },
      { path: `${B}/listings/5/check`, body: { ok: true, reasons: [] } },
      { path: `${B}/listings/5`, body: { ...listing, status: "PUBLISHED" } },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: /下\s*架/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("下架原因"), { target: { value: "停产" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确认下架/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/unpublish"))?.body).toEqual({ version: 3, reason: "停产" }));
  });
});

describe("ListingEditor AI 翻译草稿", () => {
  const zhOnly = {
    ...listing,
    content: {
      ...listing.content,
      title: bi("", "陶瓷马克杯"),
      shortText: bi("", "简述"),
      description: bi("", "长描述"),
      highlights: list([], ["可进洗碗机"]),
      specs: [{ name: bi("", "容量"), value: bi("", "350 毫升") }],
      packaging: list([], ["礼盒"]),
    },
  };
  const draft = (over: Record<string, unknown> = {}) => ({
    aiCallId: "9",
    content: {
      title: bi("Ceramic mug"),
      shortText: bi("Short"),
      description: bi("Long description"),
      badge: bi(),
      highlights: list(["Dishwasher safe"]),
      tags: list(),
      useCases: bi(),
      specs: [{ name: bi("Capacity"), value: bi("350 ml") }],
      customization: bi(),
      customOptions: list(),
      packaging: list(["Gift box"]),
      moq: bi(),
      sample: bi(),
      leadTime: bi(),
      documents: bi(),
      ...over,
    },
  });
  const open = (perms: string[], page: unknown, ...extra: Parameters<typeof serve>) => {
    serve(
      session(perms),
      ...extra,
      { path: `${B}/listings/5/check`, body: notReady },
      { path: `${B}/listings/5`, body: page },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
  };

  it("中译英：只填目标语言空着的字段，标“机器翻译，需人工确认”，不保存", async () => {
    open(SALES, zhOnly, { method: "POST", path: `${B}/listings/translate`, body: draft() });
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    await waitFor(() => expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug"));
    expect((screen.getByLabelText("短描述（English）") as HTMLInputElement).value).toBe("Short");
    expect((screen.getByLabelText("卖点（English，每行一条）") as HTMLTextAreaElement).value).toBe("Dishwasher safe");
    expect((screen.getByLabelText("规格 1 值（English）") as HTMLInputElement).value).toBe("350 ml");
    // 中文原文不动
    expect((screen.getByLabelText("标题（中文）") as HTMLInputElement).value).toBe("陶瓷马克杯");
    expect(screen.getByText(/机器翻译，需人工确认/)).toBeTruthy();
    const req = calls.find((c) => c.path.endsWith("/listings/translate"));
    expect(req?.body).toMatchObject({ from: "zh", to: "en", content: { title: { zh: "陶瓷马克杯" } } });
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });

  it("英译中：方向相反", async () => {
    open(SALES, zhOnly, { method: "POST", path: `${B}/listings/translate`, body: draft() });
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：英文 → 中文" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/listings/translate"))?.body).toMatchObject({ from: "en", to: "zh" }));
  });

  it("目标语言已有文字：默认不覆盖，确认后才覆盖", async () => {
    // listing 里标题已有 Ceramic mug / 陶瓷马克杯
    open(SALES, listing, { method: "POST", path: `${B}/listings/translate`, body: draft({ title: bi("Mug (AI)") }) });
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    await screen.findByText("要覆盖已有文字吗？");
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/标题/)).toBeTruthy();
    expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug");
    fireEvent.click(within(dialog).getByRole("button", { name: /覆盖/ }));
    await waitFor(() => expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Mug (AI)"));
  });

  it("译文数字或语言可疑：草稿照填，并提示“请核对数字：…”“请核对译文语言：…”", async () => {
    const two = {
      ...zhOnly,
      content: { ...zhOnly.content, specs: [{ name: bi("", "材质"), value: bi("", "锌") }, { name: bi(), value: bi() }, { name: bi("", "尺寸"), value: bi("", "小") }] },
    };
    open(SALES, two, {
      method: "POST",
      path: `${B}/listings/translate`,
      body: { ...draft({ specs: [{ name: bi("Material"), value: bi("Zinc") }, { name: bi("Size"), value: bi("Small") }] }), numberWarnings: ["title", "specs.1.value"], languageWarnings: ["highlights"] },
    });
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    await waitFor(() => expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug"));
    // 键 specs.1.value 是“有文字的第 2 行”，表单里是第 3 行
    expect(await screen.findByText(/请核对数字：标题、规格 3 值/)).toBeTruthy();
    expect(screen.getByText(/请核对译文语言：卖点/)).toBeTruthy();
  });

  it("目标语言已有文字：选择保留则不改", async () => {
    open(SALES, listing, { method: "POST", path: `${B}/listings/translate`, body: draft({ title: bi("Mug (AI)") }) });
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    await screen.findByText("要覆盖已有文字吗？");
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保留/ }));
    expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug");
  });

  it("翻译失败：提示后端文案，表单原样不变，没有机器翻译标记", async () => {
    open(SALES, zhOnly, { method: "POST", path: `${B}/listings/translate`, status: 503, body: { code: "B2B_AI_UNAVAILABLE", message: "AI 起草暂不可用。" } });
    fireEvent.change(await screen.findByLabelText("标题（English）"), { target: { value: "我正在写的" } });
    fireEvent.click(screen.getByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    expect(await screen.findByText("AI 起草暂不可用。")).toBeTruthy();
    expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("我正在写的");
    expect(screen.queryByText(/机器翻译，需人工确认/)).toBeNull();
  });

  /** 翻译请求挂起（测试里手动放行），其余请求照常。 */
  const gated = () => {
    let release: () => void = () => {};
    const gate = new Promise<void>((r) => (release = r));
    const inner = globalThis.fetch;
    vi.stubGlobal(
      "fetch",
      vi.fn(async (u: string, i?: RequestInit) => {
        if (String(u).endsWith("/listings/translate")) await gate;
        return inner(u, i);
      }),
    );
    return release;
  };

  it("翻译期间两个按钮都置灰", async () => {
    open(SALES, zhOnly, { method: "POST", path: `${B}/listings/translate`, body: draft() });
    const release = gated();
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    await waitFor(() => expect((screen.getByRole("button", { name: /AI 翻译草稿：英文 → 中文/ }) as HTMLButtonElement).disabled).toBe(true));
    expect((screen.getByRole("button", { name: /AI 翻译草稿：中文 → 英文/ }) as HTMLButtonElement).disabled).toBe(true);
    release();
    await waitFor(() => expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug"));
  });

  it("翻译期间改了原文：这一行的译文不套用，并说明哪些没套用；没改的照填", async () => {
    open(SALES, zhOnly, { method: "POST", path: `${B}/listings/translate`, body: draft() });
    const release = gated();
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "新标题" } });
    release();
    await waitFor(() => expect((screen.getByLabelText("短描述（English）") as HTMLInputElement).value).toBe("Short"));
    expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("");
    expect(await screen.findByText(/未套用/)).toBeTruthy();
  });

  it("翻译期间删掉前面的规格行：后面行的译文不会串到别的行", async () => {
    const two = {
      ...zhOnly,
      content: {
        ...zhOnly.content,
        specs: [
          { name: bi("", "材质"), value: bi("", "锌") },
          { name: bi("", "尺寸"), value: bi("", "小") },
        ],
      },
    };
    open(SALES, two, {
      method: "POST",
      path: `${B}/listings/translate`,
      body: draft({ specs: [{ name: bi("Material"), value: bi("Zinc") }, { name: bi("Size"), value: bi("Small") }] }),
    });
    const release = gated();
    fireEvent.click(await screen.findByRole("button", { name: "AI 翻译草稿：中文 → 英文" }));
    fireEvent.click(await screen.findByRole("button", { name: "删除规格 1" }));
    release();
    await waitFor(() => expect((screen.getByLabelText("短描述（English）") as HTMLInputElement).value).toBe("Short"));
    // 剩下的这行原来是“尺寸”（第 2 行）：它的译文可以套用，但绝不能是“Material / Zinc”
    expect((screen.getByLabelText("规格 1 名称（English）") as HTMLInputElement).value).not.toBe("Material");
    expect((screen.getByLabelText("规格 1 值（English）") as HTMLInputElement).value).not.toBe("Zinc");
  });

  it("翻译回来之前已保存：旧回复被丢弃（不弹覆盖确认、不套用）", async () => {
    open(SALES, listing, { method: "POST", path: `${B}/listings/translate`, body: draft({ title: bi("Mug (AI)") }) }, { method: "PUT", path: `${B}/listings/5`, body: listing });
    const release = gated();
    fireEvent.click(await screen.findByRole("button", { name: /AI 翻译草稿：中文 → 英文/ }));
    fireEvent.change(await screen.findByLabelText("描述（中文）"), { target: { value: "改过" } });
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    release();
    await waitFor(() => expect((screen.getByRole("button", { name: /AI 翻译草稿：中文 → 英文/ }) as HTMLButtonElement).disabled).toBe(false));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 100));
    });
    expect(screen.queryByText("要覆盖已有文字吗？")).toBeNull();
    expect((screen.getByLabelText("标题（English）") as HTMLInputElement).value).toBe("Ceramic mug");
  });

  it("没有 b2b:listing 权限（只读）时没有翻译按钮", async () => {
    open([], zhOnly);
    await screen.findByLabelText("标题（English）");
    expect(screen.queryByRole("button", { name: /AI 翻译草稿/ })).toBeNull();
  });
});

describe("ListingsPage", () => {
  it("列出展示商品并显示状态文字", async () => {
    serve(
      session(SALES),
      { path: `${B}/listings`, body: { items: [{ ...listing, status: "PUBLISHED" }], total: 1, page: 1, size: 20 } },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingsPage />);
    expect(await screen.findByText("MUG-001")).toBeTruthy();
    expect(screen.getAllByText("已发布").length).toBeGreaterThan(0);
    expect(screen.getByText("陶瓷马克杯")).toBeTruthy();
  });
});

describe("B2bCategoriesPage", () => {
  it("列出类目；类目缺信息时标不完整", async () => {
    serve(session(SALES), { path: `${B}/categories`, body: [category, { ...category, id: "12", slug: "bags", coverKey: "", name: { en: "Bags", zh: "" } }] });
    renderPage(<B2bCategoriesPage />);
    expect(await screen.findByText("drinkware")).toBeTruthy();
    expect(screen.getAllByText("不完整")).toHaveLength(1);
  });
});

describe("KbPage 冲突", () => {
  it("保存遇到版本冲突：提示内容已被他人修改", async () => {
    const article = { id: "1", code: "faq-1", category: "FAQ", sort: 0, enabled: true, version: 1, published: null, latest: { id: "2", versionNo: 1, title: { en: "Q", zh: "问" }, body: { en: "A", zh: "答" }, status: "DRAFT" } };
    serve(
      session(LEAD),
      { method: "PUT", path: `${B}/kb/1`, status: 409, body: { code: "B2B_CONFLICT", message: "This was changed by someone else. Reload and try again." } },
      { path: `${B}/kb/1`, body: article },
      { path: `${B}/kb`, body: [article] },
    );
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 faq-1/ }));
    const save = await screen.findByRole("button", { name: /保存草稿/ });
    await waitFor(() => expect((save as HTMLButtonElement).disabled).toBe(false));
    await screen.findByLabelText("标题（中文）");
    fireEvent.click(save);
    expect(await screen.findByText("内容已被他人修改，刷新后重试")).toBeTruthy();
  });
});

describe("KbPage", () => {
  it("只有 b2b:listing 时只读：没有新建按钮", async () => {
    serve(session(SALES), { path: `${B}/kb`, body: [] });
    renderPage(<KbPage />);
    await waitFor(() => expect(calls.some((c) => c.path.startsWith(`${B}/kb`))).toBe(true));
    expect(screen.queryByRole("button", { name: /新建文章/ })).toBeNull();
  });

  it("有 b2b:kb 时可新建", async () => {
    serve(session(LEAD), { path: `${B}/kb`, body: [] });
    renderPage(<KbPage />);
    expect(await screen.findByRole("button", { name: /新建文章/ })).toBeTruthy();
  });
});

describe("PublishPage", () => {
  const withStatus = (status: unknown, runs: unknown[] = [], extra: Parameters<typeof serve>[number][] = []) =>
    serve(
      session(LEAD),
      ...extra,
      { path: `${B}/publish/status`, body: status },
      { path: `${B}/publish/runs`, body: { items: runs, total: runs.length, page: 1, size: 20 } },
    );

  it.each([
    ["等待构建", publishStatus({ current: run({ status: "BUILDING", catalogVersion: null, liveAt: null }) })],
    ["已上线", publishStatus({ last: run() })],
    ["失败可重试", publishStatus({ last: run({ status: "FAILED", catalogVersion: null, liveAt: null, failCode: "STORAGE_FAILED", failDetail: "x" }) })],
    ["无改动", publishStatus({ last: run({ status: "SKIPPED", catalogVersion: null, liveAt: null }) })],
  ])("状态文案：%s", async (text, status) => {
    withStatus(status);
    renderPage(<PublishPage />);
    expect(await screen.findByTestId("publish-state")).toBeTruthy();
    await waitFor(() => expect(screen.getByTestId("publish-state").textContent).toContain(text));
  });

  it("失败原因不可自动重试（如回滚被拒、被取代）时不写“可重试”", async () => {
    withStatus(publishStatus({ last: run({ status: "FAILED", catalogVersion: null, liveAt: null, trigger: "ROLLBACK", failCode: "ROLLBACK_BLOCKED_PRODUCT", failDetail: "p1" }) }));
    renderPage(<PublishPage />);
    await waitFor(() => expect(screen.getByTestId("publish-state").textContent).toContain("回滚目标里有已封禁的产品"));
    expect(screen.getByTestId("publish-state").textContent).not.toContain("失败可重试");
    expect(screen.getByTestId("publish-state").textContent).toContain("失败");
  });

  it("封禁产品强制发布排队中、站点停在回滚版本都有提示", async () => {
    withStatus(publishStatus({ forced: true, rolledBack: true, dirty: true }));
    renderPage(<PublishPage />);
    expect(await screen.findByText(/产品被封禁，已排队强制发布/)).toBeTruthy();
    expect(screen.getByText(/站点停在回滚版本/)).toBeTruthy();
    expect(screen.getByText(/有修改等待自动发布/)).toBeTruthy();
  });

  it("手动发布遇到进行中的发布：提示信息而不是报错", async () => {
    withStatus(publishStatus(), [], [{ method: "POST", path: `${B}/publish`, status: 409, body: { code: "B2B_PUBLISH_RUNNING", message: "A publish is already running." } }]);
    renderPage(<PublishPage />);
    const btn = await screen.findByRole("button", { name: /立即发布/ });
    await waitFor(() => expect((btn as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(btn);
    expect(await screen.findByText("已有发布在进行中，请等它完成")).toBeTruthy();
  });

  it("没启用或没配好：不能发布并说明原因", async () => {
    withStatus(publishStatus({ enabled: true, configured: false }));
    renderPage(<PublishPage />);
    expect(await screen.findByText(/站点存储或构建钩子还没配好/)).toBeTruthy();
    expect((screen.getByRole("button", { name: /立即发布/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("回滚：列出曾上线的版本，确认弹窗（危险）后提交", async () => {
    const runs = [
      run({ id: "3", catalogVersion: "20261203T000000Z-cccccccc" }),
      run({ id: "2", catalogVersion: "20261201T000000Z-aaaaaaaa" }),
      run({ id: "1", status: "FAILED", catalogVersion: null, failCode: "ROLLBACK_BLOCKED_PRODUCT", failDetail: "p1", trigger: "ROLLBACK" }),
    ];
    withStatus(publishStatus({ liveVersion: "20261203T000000Z-cccccccc", last: runs[0] }), runs, [
      { method: "POST", path: `${B}/publish/rollback`, body: { runId: "9" } },
    ]);
    renderPage(<PublishPage />);
    // 回滚候选收在「回滚」页签里（变更 5-#799）
    fireEvent.click(await screen.findByRole("tab", { name: /回滚（1）/ }));
    const btn = await screen.findByRole("button", { name: /回滚到此版本/ });
    expect(screen.getAllByRole("button", { name: /回滚到此版本/ })).toHaveLength(1);
    expect(screen.getByText(/回滚目标里有已封禁的产品/)).toBeTruthy();
    fireEvent.click(btn);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /确认回滚/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/publish/rollback"))?.body).toEqual({ catalogVersion: "20261201T000000Z-aaaaaaaa" }));
  });

  it("每 15 秒轮询一次，离开页面后停止", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "setTimeout", "clearTimeout"] });
    withStatus(publishStatus());
    const { unmount } = renderPage(<PublishPage />);
    const statusCalls = () => calls.filter((c) => c.path === `${B}/publish/status`).length;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(100);
    });
    expect(statusCalls()).toBe(1);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(15_000);
    });
    expect(statusCalls()).toBe(2);
    unmount();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(statusCalls()).toBe(2);
  });
});

// ---------------------------------------------------------------- 评审修复轮 1

type Hit = { status?: number; body?: unknown } | undefined;
/** 可动态应答、并记录请求头的 fetch 桩。 */
function stubFetch(handler: (method: string, path: string, body: unknown, headers: Headers) => Hit) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({ method, path, body });
      const hit = handler(method, path, body, new Headers(init?.headers as HeadersInit));
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status: hit?.status ?? (hit ? 200 : 404),
        headers: { "content-type": "application/json" },
      });
    }),
  );
}
const conflict409 = { status: 409, body: { code: "B2B_CONFLICT", message: "changed" } };
const boom500 = { status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } };

describe("评审修复轮 1", () => {
  it("编辑器的版本与内容来自同一次载入：后台刷新来了更新的版本也不静默换版本（保存会冲突）", async () => {
    let gets = 0;
    stubFetch((m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories`) return { body: [category] };
      if (p === `${B}/listings/5/check`) return { body: notReady };
      if (p === `${B}/listings/5` && m === "GET") {
        gets++;
        return { body: gets === 1 ? listing : { ...listing, version: 4, content: { ...listing.content, title: { en: "Other", zh: "别人改的" } } } };
      }
      if (p === `${B}/listings/5` && m === "PUT") return conflict409;
      return undefined;
    });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "我的标题" } });
    await act(async () => {
      focusManager.setFocused(false);
      focusManager.setFocused(true);
    });
    await waitFor(() => expect(gets).toBeGreaterThanOrEqual(2));
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    await screen.findByText("内容已被他人修改，刷新后重试");
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ version: 3 });
    expect((screen.getByLabelText("标题（中文）") as HTMLInputElement).value).toBe("我的标题");
  });

  it("编辑器冲突后载入最新：表单换成服务端最新内容", async () => {
    let conflicted = false;
    stubFetch((m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories`) return { body: [category] };
      if (p === `${B}/listings/5/check`) return { body: notReady };
      if (p === `${B}/listings/5` && m === "GET") return { body: conflicted ? { ...listing, version: 4, content: { ...listing.content, title: { en: "Other", zh: "别人改的" } } } : listing };
      if (p === `${B}/listings/5` && m === "PUT") {
        conflicted = true;
        return conflict409;
      }
      return undefined;
    });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "我的标题" } });
    fireEvent.click(screen.getByRole("button", { name: /保存草稿/ }));
    fireEvent.click(await screen.findByRole("button", { name: /载入最新版本/ }));
    await waitFor(() => expect((screen.getByLabelText("标题（中文）") as HTMLInputElement).value).toBe("别人改的"));
  });

  it("有未保存输入时关闭抽屉要确认；没改动直接关", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: listing }, { path: `${B}/categories`, body: [category] });
    const onClose = vi.fn();
    renderPage(<ListingEditor listingId="5" onClose={onClose} />);
    await screen.findByLabelText("标题（中文）");
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    expect(onClose).toHaveBeenCalledTimes(1);
    fireEvent.change(screen.getByLabelText("标题（中文）"), { target: { value: "改了" } });
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    await screen.findAllByText("有未保存的修改，确定放弃？");
    expect(onClose).toHaveBeenCalledTimes(1);
    fireEvent.click(screen.getAllByRole("button", { name: /放弃修改/ }).at(-1)!);
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(2));
  });

  it("类目与知识库抽屉有未保存输入时关闭同样要确认", async () => {
    const article = { id: "1", code: "faq-1", category: "FAQ", sort: 0, enabled: true, version: 1, published: null, latest: { id: "2", versionNo: 1, title: { en: "Q", zh: "问" }, body: { en: "A", zh: "答" }, status: "DRAFT" } };
    serve(session(LEAD), { path: `${B}/kb/1`, body: article }, { path: `${B}/kb`, body: [article] }, { path: `${B}/categories`, body: [category] });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 faq-1/ }));
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "改了" } });
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
    cleanup();
    renderPage(<B2bCategoriesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 drinkware/ }));
    fireEvent.change(await screen.findByLabelText("名称（中文）"), { target: { value: "改了" } });
    fireEvent.click(document.querySelector(".ant-drawer-close")!);
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
  });

  it("类目保存冲突：刷新表格并在抽屉里提供加载最新", async () => {
    let updated = false;
    stubFetch((m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories` && m === "GET") return { body: updated ? [{ ...category, version: 3, name: { en: "Drinkware", zh: "新水杯" } }] : [category] };
      if (p === `${B}/categories/11` && m === "PUT") {
        updated = true;
        return conflict409;
      }
      return undefined;
    });
    renderPage(<B2bCategoriesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 drinkware/ }));
    fireEvent.change(await screen.findByLabelText("名称（中文）"), { target: { value: "我的名称" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存$/ }));
    await screen.findAllByText("内容已被他人修改，刷新后重试");
    expect((screen.getByLabelText("名称（中文）") as HTMLInputElement).value).toBe("我的名称");
    fireEvent.click(screen.getByRole("button", { name: /加载最新/ }));
    await waitFor(() => expect((screen.getByLabelText("名称（中文）") as HTMLInputElement).value).toBe("新水杯"));
    await waitFor(() => expect(screen.getAllByText("新水杯").length).toBeGreaterThan(0));
  });

  it("幂等键按提交尝试：超时 / 5xx 重试沿用，确定的 4xx 之后换新", async () => {
    const keys: (string | null)[] = [];
    const seq = [boom500, { status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "bad" } }, { body: category }];
    stubFetch((m, p, _b, h) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories` && m === "GET") return { body: [category] };
      if (p === `${B}/categories/11` && m === "PUT") {
        keys.push(h.get("Idempotency-Key"));
        return seq[keys.length - 1];
      }
      return undefined;
    });
    renderPage(<B2bCategoriesPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 drinkware/ }));
    await screen.findByLabelText("名称（中文）");
    const save = async () => {
      fireEvent.click(await screen.findByRole("button", { name: /保\s*存$/ }));
    };
    await save();
    await waitFor(() => expect(keys).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 50));
    await save();
    await waitFor(() => expect(keys).toHaveLength(2));
    await new Promise((r) => setTimeout(r, 50));
    await save();
    await waitFor(() => expect(keys).toHaveLength(3));
    expect(keys[0]).toBeTruthy();
    expect(keys[1]).toBe(keys[0]);
    expect(keys[2]).not.toBe(keys[1]);
  });

  it("上传前检查图片类型与大小（10 MB），本地化提示且不请求上传地址", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: listing }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    await screen.findByLabelText("标题（中文）");
    const input = screen.getByTestId("b2b-image-file");
    const big = new File(["x"], "a.png", { type: "image/png" });
    Object.defineProperty(big, "size", { value: 11 * 1024 * 1024 });
    fireEvent.change(input, { target: { files: [big] } });
    expect(await screen.findByText("图片不能超过 10 MB")).toBeTruthy();
    fireEvent.change(input, { target: { files: [new File(["x"], "a.gif", { type: "image/gif" })] } });
    expect(await screen.findByText("图片只能是 jpg、png 或 webp")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/media/uploads"))).toBe(false);
  });

  it("加载失败时显示错误和重试，而不是一直转圈或写“还没有发布过”", async () => {
    stubFetch((_m, p) => (p === "/api/admin/v1/session" ? { body: { staffId: "2", permissions: LEAD } } : p.startsWith(B) ? boom500 : undefined));
    renderPage(<PublishPage />);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    expect(screen.queryByText("还没有发布过")).toBeNull();
    cleanup();
    renderPage(<ListingsPage />);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    cleanup();
    renderPage(<KbPage />);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    cleanup();
    renderPage(<B2bCategoriesPage />);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    cleanup();
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    expect(screen.getAllByRole("button", { name: /重\s*试/ }).length).toBeGreaterThan(0);
  });

  it("知识库有未保存修改时发布草稿置灰并提示", async () => {
    const article = { id: "1", code: "faq-1", category: "FAQ", sort: 0, enabled: true, version: 1, published: null, latest: { id: "2", versionNo: 1, title: { en: "Q", zh: "问" }, body: { en: "A", zh: "答" }, status: "DRAFT" } };
    serve(session(LEAD), { path: `${B}/kb/1`, body: article }, { path: `${B}/kb`, body: [article] });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 faq-1/ }));
    const publish = await screen.findByRole("button", { name: /发布草稿/ });
    await waitFor(() => expect((publish as HTMLButtonElement).disabled).toBe(false));
    fireEvent.change(await screen.findByLabelText("标题（中文）"), { target: { value: "改了" } });
    expect((screen.getByRole("button", { name: /发布草稿/ }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText("有未保存的修改，先保存才能发布")).toBeTruthy();
  });

  it("发布记录分页：还有更多时可加载更多（回滚候选随之扩大）", async () => {
    stubFetch((_m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: LEAD } };
      if (p.startsWith(`${B}/publish/status`)) return { body: publishStatus() };
      if (p.startsWith(`${B}/publish/runs`)) return { body: { items: [run()], total: 25, page: 1, size: 20 } };
      return undefined;
    });
    renderPage(<PublishPage />);
    fireEvent.click(await screen.findByRole("button", { name: /加载更多/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("/publish/runs") && c.path.includes("size=40"))).toBe(true));
  });
});

describe("评审修复轮 2", () => {
  it("类目新鲜载入失败：不显示空表单，保存置灰，不会变成新建", async () => {
    let fail = false;
    stubFetch((m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories` && m === "GET") return fail ? boom500 : { body: [category] };
      return undefined;
    });
    renderPage(<B2bCategoriesPage />);
    const edit = await screen.findByRole("button", { name: /编辑 drinkware/ });
    fail = true;
    fireEvent.click(edit);
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    expect(screen.queryByLabelText("名称（中文）")).toBeNull();
    const save = screen.getByRole("button", { name: /保\s*存$/ }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.click(save);
    expect(calls.some((c) => c.method === "POST")).toBe(false);
  });

  it("类目已不在列表里：提示不存在而不是一直转圈", async () => {
    let gone = false;
    stubFetch((m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: SALES } };
      if (p === `${B}/categories` && m === "GET") return { body: gone ? [] : [category] };
      return undefined;
    });
    renderPage(<B2bCategoriesPage />);
    const edit = await screen.findByRole("button", { name: /编辑 drinkware/ });
    gone = true;
    fireEvent.click(edit);
    expect(await screen.findByText("这个类目已不存在，请关闭后刷新列表")).toBeTruthy();
    expect(screen.queryByLabelText("名称（中文）")).toBeNull();
  });

  it("知识库文章载入失败：不显示空表单，保存置灰", async () => {
    const article = { id: "1", code: "faq-1", category: "FAQ", sort: 0, enabled: true, version: 1, published: null, latest: { id: "2", versionNo: 1, title: { en: "Q", zh: "问" }, body: { en: "A", zh: "答" }, status: "DRAFT" } };
    stubFetch((_m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: LEAD } };
      if (p === `${B}/kb/1`) return boom500;
      if (p.startsWith(`${B}/kb`)) return { body: [article] };
      return undefined;
    });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 faq-1/ }));
    expect((await screen.findAllByText("加载失败")).length).toBeGreaterThan(0);
    expect(screen.queryByLabelText("标题（中文）")).toBeNull();
    expect((screen.getByRole("button", { name: /保存草稿/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("发布记录到 100 条（后端上限）后不再显示加载更多", async () => {
    stubFetch((_m, p) => {
      if (p === "/api/admin/v1/session") return { body: { staffId: "2", permissions: LEAD } };
      if (p.startsWith(`${B}/publish/status`)) return { body: publishStatus() };
      if (p.startsWith(`${B}/publish/runs`)) return { body: { items: Array.from({ length: 100 }, (_, i) => run({ id: String(i), catalogVersion: null, status: "SKIPPED" })), total: 130, page: 1, size: 100 } };
      return undefined;
    });
    renderPage(<PublishPage />);
    await screen.findAllByText("无改动");
    expect(screen.queryByRole("button", { name: /加载更多/ })).toBeNull();
  });
});

describe("T5 终版对接", () => {
  it("每个 PublishFailCode 都有可读文案（取自生成的接口类型）", async () => {
    const { FAIL_CODE } = await import("./b2bApi");
    const src = readFileSync(join(process.cwd(), "..", "api-client", "src", "generated", "admin.ts"), "utf8");
    const union = src.match(/failCode\?: ("EMPTY_CATEGORIES"[^;]+);/)?.[1] ?? "";
    const codes = [...union.matchAll(/"([A-Z_]+)"/g)].map((m) => m[1]);
    expect(codes.length).toBeGreaterThan(10);
    expect(codes).toContain("ROLLED_BACK_HASH_UNKNOWN");
    for (const c of codes) expect(FAIL_CODE[c], c).toBeTruthy();
  });

  it("站点停在回滚版本且分不清新修改：提示手动发布", async () => {
    serve(
      session(LEAD),
      { path: `${B}/publish/status`, body: publishStatus({ rolledBack: true, rolledBackHashUnknown: true, last: run({ status: "SKIPPED", catalogVersion: null, failCode: "ROLLED_BACK_HASH_UNKNOWN" }) }) },
      { path: `${B}/publish/runs`, body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<PublishPage />);
    expect(await screen.findByText("站点处于回滚状态，有改动未自动上线，确认后手动发布")).toBeTruthy();
    await waitFor(() => expect(screen.getByTestId("publish-state").textContent).not.toContain("内容和线上一样"));
  });
});

// 终审 I4：后台能填而站点不显示的内容要标明，免得运营当成发布故障
describe("标明哪些内容显示在站点", () => {
  const kbArticle = (over: Record<string, unknown>) => ({ id: "1", code: "sample-policy", category: "SAMPLE", sort: 0, enabled: true, version: 1, published: null, latest: { id: "2", versionNo: 1, title: { en: "T", zh: "题" }, body: { en: "B", zh: "文" }, status: "DRAFT" }, ...over });

  it("商品编辑：定制服务与起订量数字注明填了才显示在站点；样品、交期、证书说明留空时的显示", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: listing }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    await screen.findByLabelText("定制服务（中文）");
    expect(screen.getAllByText("填了就显示在站点商品页，空着不显示")).toHaveLength(2);
    for (const field of ["定制服务", "起订量（数字，可空）"]) {
      const item = screen.getByText(field, { selector: "label" }).closest(".ant-form-item")!;
      expect(within(item as HTMLElement).getByText("填了就显示在站点商品页，空着不显示")).toBeTruthy();
    }
    expect(screen.getAllByText("起订量说明、样品、交期、证书与文件都留空时站点只显示起订量一行；填了任何一项，留空的显示“按询盘确认”")).toHaveLength(1);
    // 链接名占位不能是站点旧跳转占用的名字
    expect((screen.getByPlaceholderText("canvas-pouch") as HTMLInputElement).value).toBe("ceramic-mug");
  });

  it("知识库列表：四个站点占用的编码与 FAQ 标“显示在站点”，其余标“不显示在站点”", async () => {
    const rows = [
      ...["site-note", "site-packaging", "site-terms", "site-flow"].map((code, i) => kbArticle({ id: `${10 + i}`, code, category: "COMPANY" })),
      kbArticle({ id: "20", code: "faq-1", category: "FAQ" }),
      kbArticle({ id: "21", code: "sample-policy", category: "SAMPLE" }),
      kbArticle({ id: "22", code: "site-story", category: "COMPANY" }),
    ];
    serve(session(LEAD), { path: `${B}/kb`, body: rows });
    renderPage(<KbPage />);
    await screen.findByText("sample-policy");
    expect(screen.getAllByText("显示在站点")).toHaveLength(5);
    expect(screen.getAllByText("不显示在站点")).toHaveLength(2);
    for (const code of ["sample-policy", "site-story"]) {
      expect(within(screen.getByText(code).closest("tr")!).getByText("不显示在站点")).toBeTruthy();
    }
  });

  it("停用站点占用的文章要确认，说明哪个区块会消失；确认后才提交；启用不用确认", async () => {
    const article = kbArticle({ code: "site-terms", category: "TERMS" });
    serve(session(LEAD), { method: "POST", path: `${B}/kb/1/enabled`, body: { ...article, enabled: false } }, { path: `${B}/kb/1`, body: article }, { path: `${B}/kb`, body: [article] });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 site-terms/ }));
    fireEvent.click(await screen.findByRole("switch", { name: "启用文章" }));
    expect(await screen.findByText("停用后，商品页不再显示“交易条款”区块（下次站点发布生效）。确定停用？")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/enabled"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "确认停用" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/enabled"))?.body).toEqual({ enabled: false }));
  });

  it("停用普通文章不弹确认", async () => {
    const article = kbArticle({});
    serve(session(LEAD), { method: "POST", path: `${B}/kb/1/enabled`, body: { ...article, enabled: false } }, { path: `${B}/kb/1`, body: article }, { path: `${B}/kb`, body: [article] });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编辑 sample-policy/ }));
    fireEvent.click(await screen.findByRole("switch", { name: "启用文章" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/enabled"))).toBe(true));
    expect(screen.queryByText(/商品页不再显示/)).toBeNull();
  });

  it("新建文章：按编码与分类提示会不会显示在站点", async () => {
    serve(session(LEAD), { path: `${B}/kb`, body: [] });
    renderPage(<KbPage />);
    fireEvent.click(await screen.findByRole("button", { name: /新建文章/ }));
    // 缺省分类 FAQ
    expect(await screen.findByText("发布后显示在站点：常见问题")).toBeTruthy();
    fireEvent.change(screen.getByPlaceholderText("sample-policy"), { target: { value: "site-flow" } });
    expect(await screen.findByText("发布后显示在站点：下单流程")).toBeTruthy();
  });

  it("类目页：注明首页 5 个内置类目的方块用站点固定文案", async () => {
    serve(session(SALES), { path: `${B}/categories`, body: [category] });
    renderPage(<B2bCategoriesPage />);
    expect(await screen.findByText("首页的类目方块：内置的 5 个类目（gifts-crafts、party、home、apparel、beauty）用站点固定文案，这里改名称、简介不会改变方块；首页的场景卡片与“浏览五个产品入口”标题也是固定文案，新增或停用类目不会跟着变。目录页、商品页与首页精选用这里的内容，新增的类目方块按这里的名称、简介显示。")).toBeTruthy();
  });
});

// staging 用 http 打开后台（非安全上下文）时浏览器没有 crypto.randomUUID，编辑页曾直接崩溃
describe("非安全上下文（没有 crypto.randomUUID）", () => {
  it("商品编辑页能打开并发布", async () => {
    const real = globalThis.crypto;
    vi.stubGlobal("crypto", { getRandomValues: (a: Uint8Array) => real.getRandomValues(a) });
    serve(
      session(SALES),
      { method: "POST", path: `${B}/listings/5/publish`, body: { ...listing, status: "PUBLISHED", version: 4 } },
      { path: `${B}/listings/5/check`, body: { ok: true, reasons: [] } },
      { path: `${B}/listings/5`, body: listing },
      { path: `${B}/categories`, body: [category] },
    );
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    const publish = (await screen.findByRole("button", { name: /发\s*布$/ })) as HTMLButtonElement;
    await waitFor(() => expect(publish.disabled).toBe(false));
    fireEvent.click(publish);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/listings/5/publish"))).toBe(true));
  });
});

describe("缩略图、上传控件与系统下架原因", () => {
  const withUrl = { ...listing, media: [{ objectKey: "product/2026/11/a.jpg", url: "https://cdn.test/product/2026/11/a.jpg", alt: { en: "Front", zh: "正面" } }] };

  it("编辑器：已有展示图显示 64 px 缩略图（地址来自读侧 url，替代文本取内容里的 alt），加载失败有兜底", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: withUrl }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    const img = (await screen.findByAltText("正面")) as HTMLImageElement;
    expect(img.getAttribute("src")).toBe("https://cdn.test/product/2026/11/a.jpg");
    expect(img.getAttribute("width")).toBe("64");
    fireEvent.error(img);
    await waitFor(() => expect((screen.getByAltText("正面") as HTMLImageElement).getAttribute("src")).toMatch(/^data:/));
  });

  it("列表：首张展示图缩略图", async () => {
    serve(session(SALES), { path: `${B}/listings`, body: { items: [withUrl], total: 1, page: 1, size: 20 } }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingsPage />);
    const img = (await screen.findByAltText("正面")) as HTMLImageElement;
    expect(img.getAttribute("src")).toBe("https://cdn.test/product/2026/11/a.jpg");
    expect(img.getAttribute("width")).toBe("48");
  });

  it("类目：表格与抽屉里显示封面", async () => {
    const cat = { ...category, coverUrl: "https://cdn.test/product/cover.jpg" };
    serve(session(SALES), { path: `${B}/categories`, body: [cat] });
    renderPage(<B2bCategoriesPage />);
    const img = (await screen.findByAltText("封面")) as HTMLImageElement;
    expect(img.getAttribute("src")).toBe("https://cdn.test/product/cover.jpg");
    fireEvent.click(screen.getByRole("button", { name: /编辑 drinkware/ }));
    await screen.findByLabelText("名称（中文）");
    const imgs = screen.getAllByAltText("封面") as HTMLImageElement[];
    expect(imgs.length).toBeGreaterThan(1);
    for (const i of imgs) expect(i.getAttribute("src")).toBe("https://cdn.test/product/cover.jpg");
  });

  it("类目封面没有替代文本时用类目名称作 alt", async () => {
    serve(session(SALES), { path: `${B}/categories`, body: [{ ...category, coverAlt: { en: "", zh: "" }, coverUrl: "https://cdn.test/product/cover.jpg" }] });
    renderPage(<B2bCategoriesPage />);
    expect(await screen.findByAltText("水杯")).toBeTruthy();
  });

  it("原生文件选择框只做视觉隐藏（不是可见控件），由按钮触发", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: listing }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    await screen.findByLabelText("标题（中文）");
    const input = screen.getByTestId("b2b-image-file") as HTMLInputElement;
    expect(input.style.position).toBe("absolute");
    expect(input.style.width).toBe("1px");
    expect(input.getAttribute("tabindex")).toBe("-1");
    expect(input.parentElement?.tagName).toBe("SPAN");
    expect(input.getAttribute("aria-hidden")).toBe("true");
    expect(screen.getAllByRole("button", { name: "上传展示图" })).toHaveLength(1);
    expect(screen.queryByLabelText("上传展示图")).toBeNull();
    const click = vi.spyOn(input, "click");
    fireEvent.click(screen.getByRole("button", { name: "上传展示图" }));
    expect(click).toHaveBeenCalled();
  });

  it("系统下架原因代码显示为本地化文案，运营填的原因原样显示", async () => {
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: { ...listing, status: "UNPUBLISHED", unpublishReason: "PRODUCT_BLOCKED" } }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(await screen.findByText(/关联产品已封禁，系统自动下架/)).toBeTruthy();
    expect(screen.queryByText(/PRODUCT_BLOCKED/)).toBeNull();
    cleanup();
    serve(session(SALES), { path: `${B}/listings/5/check`, body: notReady }, { path: `${B}/listings/5`, body: { ...listing, status: "UNPUBLISHED", unpublishReason: "季节性下架" } }, { path: `${B}/categories`, body: [category] });
    renderPage(<ListingEditor listingId="5" onClose={() => {}} />);
    expect(await screen.findByText(/季节性下架/)).toBeTruthy();
  });
});
