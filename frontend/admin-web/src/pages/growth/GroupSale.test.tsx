import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { GroupSaleEditorPage } from "./GroupSaleEditorPage";
import { GroupSalesPage } from "./GroupSalesPage";
import { fromLocalInput, toLocalInput } from "./groupSaleApi";
import { drawCard, shortPrice } from "./groupSaleCard";

vi.mock("./groupSaleCard", async (orig) => ({
  ...(await orig<typeof import("./groupSaleCard")>()),
  drawCard: vi.fn(async () => new File(["x"], "card.jpg", { type: "image/jpeg" })),
}));

const stats = { opens: 12, orders: 3, sales: "85.70", currency: "CNY" };
const items = ["1", "2", "3"].map((id) => ({ productId: id, title: `商品${id}`, imageUrl: `https://img.test/${id}.jpg`, price: "19.90", priceVaries: false, available: true }));
const sale = {
  saleId: "77",
  title: "第 1 期",
  endsAt: "2027-01-05T12:00:00Z",
  status: "DRAFT",
  cardImageUrl: "https://img.test/card.jpg",
  cardStale: false,
  version: 2,
  items,
  channels: [{ channelId: "9", code: "abc", name: "老客群", stats }],
  deliveryModes: ["EXPRESS", "PICKUP"],
};
const session = { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["growth:read", "growth:edit"], siteCountry: "CN", siteBusinessZone: "Asia/Shanghai" } };
const base = "/api/admin/v1/growth/group-sales";
const upload = { method: "POST", path: `${base}/card-uploads`, body: { putUrl: "https://minio.test/put", publicUrl: "https://img.test/new.jpg", contentType: "image/jpeg" } };

/** 路由带 :saleId，renderPage 用具体路径注册，所以这里直接换掉 useParams。 */
let saleId = "77";
vi.mock("react-router", async (orig) => ({ ...(await orig<typeof import("react-router")>()), useParams: () => ({ saleId }) }));

describe("群选活动（cn-#168）", () => {
  beforeEach(() => {
    calls.length = 0;
    saleId = "77";
    vi.mocked(drawCard).mockClear();
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列表显示状态与合计", async () => {
    serve(session, { path: base, body: [{ saleId: "77", title: "第 1 期", endsAt: sale.endsAt, status: "PUBLISHED", itemCount: 3, stats }] });
    renderPage(<GroupSalesPage />);
    const row = (await screen.findByText("第 1 期")).closest("tr") as HTMLElement;
    expect(within(row).getByText("进行中")).toBeTruthy();
    expect(within(row).getByText("¥85.70")).toBeTruthy();
    expect(await screen.findByRole("button", { name: "新建群选" })).toBeTruthy();
  });

  it("只改文案不重新拼图；截止时间按北京时间显示、原样存回", async () => {
    serve(session, { method: "PUT", path: `${base}/77`, body: { ...sale, version: 3 } }, { path: `${base}/77`, body: sale });
    renderPage(<GroupSaleEditorPage />);
    await waitFor(() => expect((screen.getByLabelText(/截止时间/) as HTMLInputElement).value).toBe("2027-01-05T20:00"));
    fireEvent.change(screen.getByLabelText(/群消息文案/), { target: { value: "今晚截止" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === "PUT")).toHaveLength(1));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ version: 2, endsAt: "2027-01-05T12:00:00.000Z", productIds: ["1", "2", "3"], messageText: "今晚截止", deliveryModes: ["EXPRESS", "PICKUP"], cardImageUrl: sale.cardImageUrl });
    expect(await screen.findByText("已保存")).toBeTruthy();
    expect(drawCard).not.toHaveBeenCalled();
  });

  it("价格变了：提示，并在保存时重新拼图、上传、存回新地址", async () => {
    const stale = { ...sale, cardStale: true };
    serve(session, upload, { method: "PUT", path: "https://minio.test/put", body: {} }, { method: "PUT", path: `${base}/77`, body: { ...stale, version: 3 } }, { path: `${base}/77`, body: stale });
    // 直传的请求体是文件，桩按 JSON 解析会报错，这里只对它放行
    const stub = globalThis.fetch;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => (url.startsWith("https://minio.test") ? Promise.resolve(new Response(null, { status: 200 })) : stub(url, init)));
    renderPage(<GroupSaleEditorPage />);
    expect(await screen.findByText(/商品或价格变了/)).toBeTruthy();
    await waitFor(() => expect((screen.getByLabelText("标题") as HTMLInputElement).value).toBe("第 1 期"));
    fireEvent.click(await screen.findByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === "PUT")).toHaveLength(2));
    expect(drawCard).toHaveBeenCalledWith(items[0], "¥");
    expect(calls.filter((c) => c.method === "PUT")[1].body).toMatchObject({ version: 3, cardImageUrl: "https://img.test/new.jpg" });
  });

  it("加群、看小程序码；已结束的只读", async () => {
    serve(
      session,
      { method: "POST", path: `${base}/77/channels`, body: { ...sale, channels: [...sale.channels, { channelId: "10", code: "d", name: "新客群", stats }] } },
      { path: `${base}/77/channels/9/qr-code`, body: { imageBase64: "QUJD" } },
      { path: `${base}/77`, body: sale },
    );
    renderPage(<GroupSaleEditorPage />);
    fireEvent.change(await screen.findByLabelText("群名称"), { target: { value: " 新客群 " } });
    fireEvent.click(screen.getByRole("button", { name: "添加群" }));
    expect(await screen.findByText("新客群")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ name: "新客群" });
    fireEvent.click(screen.getAllByRole("button", { name: "小程序码" })[0]);
    const img = await within(await lastDialog()).findByAltText("小程序码");
    expect(img.getAttribute("src")).toBe("data:image/jpeg;base64,QUJD");

    cleanup();
    serve(session, { path: `${base}/77`, body: { ...sale, status: "ENDED" } });
    renderPage(<GroupSaleEditorPage />);
    expect(await screen.findByText("已结束")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /保\s?存/ })).toBeNull();
  });

  it("发布要先确认；缺货商品有提示；保存失败显示原因并留在原页", async () => {
    const missing = { ...sale, items: [{ ...items[0], available: false }, items[1], items[2]] };
    serve(
      session,
      { method: "POST", path: `${base}/77/publish`, body: { ...missing, status: "PUBLISHED", version: 3 } },
      { method: "PUT", path: `${base}/77`, status: 409, body: { code: "GRW_GROUP_SALE_CHANGED", message: "这期群选已被别人改过" } },
      { path: `${base}/77`, body: missing },
    );
    renderPage(<GroupSaleEditorPage />);
    expect(await screen.findByText("这些商品下架或没货了，群友买不了：商品1")).toBeTruthy();
    await waitFor(() => expect((screen.getByLabelText("标题") as HTMLInputElement).value).toBe("第 1 期"));
    fireEvent.click(await screen.findByRole("button", { name: /保\s?存/ }));
    expect(await screen.findByText(/这期群选已被别人改过/)).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: /发\s?布/ }));
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.click(await screen.findByRole("button", { name: /确\s?定|OK/ }));
    expect(await screen.findByText("进行中")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ version: 2 });
    expect(await screen.findByRole("button", { name: "提前结束" })).toBeTruthy();
  });

  it("配送方式只留自提能保存；一种都不选不能保存", async () => {
    serve(session, { method: "PUT", path: `${base}/77`, body: { ...sale, deliveryModes: ["PICKUP"], version: 3 } }, { path: `${base}/77`, body: sale });
    renderPage(<GroupSaleEditorPage />);
    await waitFor(() => expect((screen.getByLabelText("标题") as HTMLInputElement).value).toBe("第 1 期"));
    fireEvent.click(screen.getByLabelText("快递"));
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ deliveryModes: ["PICKUP"] }));
    expect(await screen.findByText("已保存")).toBeTruthy();
    fireEvent.click(screen.getByLabelText("到店自提"));
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    expect(await screen.findByText("请至少选一种配送方式")).toBeTruthy();
    expect(calls.filter((c) => c.method === "PUT")).toHaveLength(1);
  });

  it("价格写法", () => {
    expect(["19.90", "20.00", "100"].map(shortPrice)).toEqual(["19.9", "20", "100"]);
  });

  it("时间换算按给定时区来回一致", () => {
    expect(fromLocalInput("2027-01-05T20:00", "Asia/Shanghai")).toBe("2027-01-05T12:00:00.000Z");
    expect(toLocalInput("2027-01-05T12:00:00Z", "America/Los_Angeles")).toBe("2027-01-05T04:00");
  });
});
