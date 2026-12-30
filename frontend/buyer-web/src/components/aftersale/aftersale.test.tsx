import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { createTranslator } from "next-intl";
import zhCN from "../../../messages/zh-CN.json";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { orderDetail } from "@/lib/trade.fixture";
import { UploadError, aftersaleApi, cancelLabel, collapseRepeats, progressDone, progressIndex, refundEstimate } from "@/lib/aftersale";
import { OrderDetailView } from "@/components/trade/orders-view";
import ReturnsPage from "@/app/returns/page";
import ReturnDetailPage from "@/app/returns/[aftersaleNo]/page";
import ReturnRequestPage from "@/app/orders/[orderNo]/return/page";
import NotReceivedPage from "@/app/orders/[orderNo]/not-received/page";
import { NotReceivedView, ReturnRequestView } from "./request-views";
import { ReturnDetailView, ReturnsView } from "./returns-views";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

const usd = (amount: string) => ({ amount, currency: "USD" });

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
      calls.push({ method, path, body });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const eligibility = (over: Record<string, unknown> = {}) => ({
  allowedTypes: ["RETURN_REFUND", "REFUND_ONLY_SHIPPED", "RESHIP"],
  reasons: [
    { code: "NO_LONGER_NEEDED", name: "No longer needed", responsibility: "BUYER", requireEvidence: false },
    { code: "DEFECTIVE", name: "Defective", responsibility: "SELLER", requireEvidence: true },
  ],
  maxQuantity: "2",
  maxRefundable: usd("106.00"),
  deadline: "2026-12-10T07:59:59Z",
  returnMethods: ["PREPAID_LABEL", "QR_CODE", "BUYER_SELF"],
  estimatedLabelFee: usd("7.99"),
  policyIn: true,
  giftsToReturn: [{ giftItemId: "77", title: "Filter", quantity: "1", deductIfNotReturned: usd("12.00") }],
  refundByQuantity: [usd("53.00"), usd("106.00")],
  ...over,
});

const detail = (over: Record<string, unknown> = {}) => ({
  summary: {
    aftersaleNo: "AS1",
    orderNo: "S1",
    type: "RETURN_REFUND",
    status: "WAIT_BUYER_RETURN",
    applyAmount: usd("53.00"),
    refundTotal: null,
    firstItemTitle: "Kettle",
  },
  responsibility: "BUYER",
  items: [{ itemId: "9", title: "Kettle", itemType: "GOODS", quantity: "1", applyAmount: usd("53.00") }],
  gifts: [],
  refundFreight: usd("0.00"),
  returnLabelFee: usd("6.50"),
  giftDeduction: usd("12.00"),
  returnShipment: {
    method: "PREPAID_LABEL",
    carrierCode: "USPS",
    trackingNo: "9400",
    labelUrl: "https://labels/AS1.pdf",
    qrCodeUrl: "https://labels/AS1.png",
    shipBy: "2026-12-01T00:00:00Z",
  },
  timeline: [
    {
      actorType: "SYSTEM",
      action: "APPROVE",
      content: null,
      evidenceUrls: ["https://s3.example.test/aftersale/2026/11/7-a.jpg?X-Amz-Signature=s"],
      at: "2026-11-01T10:00:00Z",
    },
    { actorType: "SELLER", action: "REJECT", content: "Item shows signs of use", evidenceUrls: [], at: "2026-11-02T10:00:00Z" },
    { actorType: "SYSTEM", action: "SOMETHING_NEW", content: null, evidenceUrls: [], at: "2026-11-03T10:00:00Z" },
  ],
  actions: ["CANCEL", "DOWNLOAD_LABEL", "SUBMIT_RETURN", "ESCALATE"],
  ...over,
});

describe("lib/aftersale", () => {
  it("按件预估取后端、进度与取消文案", () => {
    // 预估只取后端按件给出的金额（变更 iteration-5 #744），补发为 0，后端没给就不显示
    const el = { refundByQuantity: [usd("3.33"), usd("6.66"), usd("10.00")] };
    expect(refundEstimate(el, "RETURN_REFUND", 1)).toBe("3.33");
    expect(refundEstimate(el, "RETURN_REFUND", 3)).toBe("10.00");
    expect(refundEstimate(el, "RESHIP", 2)).toBe("0.00");
    expect(refundEstimate({}, "RETURN_REFUND", 1)).toBeUndefined();
    // 保留赠品扣款（cn-#64）：按分相减，不低于 0
    expect(refundEstimate(el, "RETURN_REFUND", 1, "1.11")).toBe("2.22");
    expect(refundEstimate(el, "RETURN_REFUND", 1, "9.99")).toBe("0.00");
    expect(progressIndex("WAIT_BUYER_RETURN")).toBe(1);
    expect(progressIndex("WAIT_SELLER_RECEIVE")).toBe(2);
    expect(progressIndex("WAIT_SELLER_RECEIVE", { signedAt: "2026-11-01" })).toBe(3);
    expect(progressIndex("REFUNDING")).toBe(2);
    expect(progressIndex("REFUNDING", { signedAt: "2026-11-01" })).toBe(3);
    expect(progressIndex("REFUNDED")).toBe(4);
    expect(progressIndex("WAIT_SELLER_AUDIT")).toBe(0);
    // 首扫即退（变更 iteration-5 #741）：已退款但仓库未签收，“已到仓”不亮
    expect(progressDone("REFUNDED", { shippedAt: "2026-11-01" })).toEqual([true, true, true, false, true]);
    expect(progressDone("REFUNDED", { shippedAt: "2026-11-01", signedAt: "2026-11-03" })).toEqual([true, true, true, true, true]);
    expect(progressDone("REFUNDING", { shippedAt: "2026-11-01" })).toEqual([true, true, true, false, false]);
    expect(progressDone("WAIT_BUYER_RETURN", null)).toEqual([true, true, false, false, false]);
    expect(cancelLabel(new Date(Date.now() + 60_000).toISOString(), testT("lib.aftersale"))).toBe("Cancel order");
    expect(cancelLabel("2020-01-01T00:00:00Z", testT("lib.aftersale"))).toBe("Request cancellation");
    expect(cancelLabel(null, testT("lib.aftersale"))).toBe("Cancel order");
  });

  it("凭证上传：预签名后直传", async () => {
    serve(
      { method: "POST", path: "/api/buyer/v1/aftersales/evidence-uploads", body: { fileKey: "aftersale/k.jpg", uploadUrl: "https://s3/put" } },
      { method: "PUT", path: "https://s3/put", status: 200, body: {} },
    );
    const key = await aftersaleApi.upload(new File(["x"], "a.jpg", { type: "image/jpeg" }));
    expect(key).toBe("aftersale/k.jpg");
    serve({ method: "POST", path: "/api/buyer/v1/aftersales/evidence-uploads", body: { fileKey: "k", uploadUrl: "https://s3/bad" } });
    await expect(aftersaleApi.upload(new File(["x"], "a.jpg", { type: "image/jpeg" }))).rejects.toThrow(UploadError);
  });
});

describe("订单详情的售后入口", () => {
  it("冷静期内一键取消；已发货显示退货与没收到包裹入口", async () => {
    const deadline = new Date(Date.now() + 20 * 60_000).toISOString();
    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", actions: [{ code: "CANCEL_AFTER_PAY", enabled: true, deadline }] }) },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText(/Your order is being canceled/)).toBeTruthy();
    cleanup();

    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", actions: [{ code: "CANCEL_AFTER_PAY", enabled: true, deadline: "2020-01-01T00:00:00Z" }] }) },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Request cancellation" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText(/trying to stop your shipment/)).toBeTruthy();
    cleanup();

    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", actions: [{ code: "CANCEL_AFTER_PAY", enabled: true }] }) },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText(/We've received your cancellation request/)).toBeTruthy();
    cleanup();

    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", actions: [{ code: "CANCEL_AFTER_PAY", enabled: true, deadline: "2020-01-01T00:00:00Z" }] }) },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 409, body: { code: "TRADE_CANCEL_NOT_ALLOWED", message: "This order can't be canceled." } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Request cancellation" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText("This order can't be canceled.")).toBeTruthy();
    cleanup();

    serve({
      path: "/api/buyer/v1/orders/S1",
      body: orderDetail({
        status: "SHIPPED",
        statusText: "Shipped",
        actions: [
          { code: "CANCEL_AFTER_PAY", enabled: false, reason: "This order has shipped." },
          { code: "APPLY_RETURN:9", enabled: true },
          { code: "REPORT_NOT_RECEIVED", enabled: true },
        ],
      }),
    });
    render(<OrderDetailView orderNo="S1" />);
    expect((await screen.findByRole("link", { name: "Return or refund" })).getAttribute("href")).toBe("/orders/S1/return?item=9");
    expect(screen.getByRole("link", { name: "Didn't get your package?" }).getAttribute("href")).toBe("/orders/S1/not-received");
    expect(screen.getByText("This order has shipped.")).toBeTruthy();
  });
});

describe("订单详情次要入口按状态显示（变更 iteration-5 #1047）", () => {
  const show = async (body: Record<string, unknown>) => {
    serve({ path: "/api/buyer/v1/orders/S1", body: orderDetail(body) });
    render(<OrderDetailView orderNo="S1" />);
    await screen.findByRole("link", { name: "Contact customer service" });
    const has = (name: string) => screen.queryByRole("link", { name }) !== null;
    const r = { complaint: has("File a complaint"), records: has("Your returns & refunds"), item: has("Return or refund") };
    cleanup();
    return r;
  };
  const receipt = { code: "DOWNLOAD_RECEIPT", enabled: true };
  const shipped = [{ label: "Shipped", at: "2026-12-01T00:00:00Z" }];

  it("联系客服始终有；投诉在付款后有、发货前取消的没有；退货入口只在发过货后有", async () => {
    expect(await show({ status: "WAIT_PAY", actions: [], timeline: [] })).toEqual({ complaint: false, records: false, item: false });
    expect(await show({ status: "CLOSED", actions: [{ code: "DOWNLOAD_RECEIPT", enabled: false }], timeline: [] })).toEqual({ complaint: false, records: false, item: false });
    expect(await show({ status: "WAIT_SHIP", actions: [receipt], timeline: [] })).toEqual({ complaint: true, records: false, item: false });
    // 付款后、发货前取消：只留联系客服
    expect(await show({ status: "CLOSED", actions: [receipt], timeline: [] })).toEqual({ complaint: false, records: false, item: false });
    // 发货后退款关闭：保留退款记录入口
    expect(await show({ status: "CLOSED", actions: [receipt], timeline: shipped })).toEqual({ complaint: true, records: true, item: false });
    expect(await show({ status: "COMPLETED", actions: [receipt, { code: "APPLY_RETURN:9", enabled: true }], timeline: shipped })).toEqual({ complaint: true, records: true, item: true });
  });

  it("商品行入口与“没收到包裹”只看后端给的动作（变更 iteration-5 #1048）", async () => {
    const lines = [
      { itemId: "9", title: "Mug", quantity: "1", itemType: "GOODS" },
      { itemId: "10", title: "Bowl", quantity: "1", itemType: "GOODS" },
    ];
    const open = async (actions: { code: string; enabled: boolean }[]) => {
      serve({ path: "/api/buyer/v1/orders/S1", body: orderDetail({ status: "SHIPPED", actions, timeline: shipped, lines }) });
      render(<OrderDetailView orderNo="S1" />);
      await screen.findByRole("link", { name: "Contact customer service" });
      const hrefs = (name: string) => screen.queryAllByRole("link", { name }).map((a) => a.getAttribute("href"));
      const r = { apply: hrefs("Return or refund"), view: hrefs("View return status"), lost: hrefs("Didn't get your package?") };
      cleanup();
      return r;
    };
    // 已发货但后端没给动作（未到时间、退回途中、已全部退款）：都不显示
    expect(await open([receipt])).toEqual({ apply: [], view: [], lost: [] });
    // 一件售后处理中、另一件可申请
    expect(await open([receipt, { code: "VIEW_RETURN:9", enabled: true }, { code: "APPLY_RETURN:10", enabled: true }])).toEqual({
      apply: ["/orders/S1/return?item=10"],
      view: ["/returns"],
      lost: [],
    });
    expect((await open([receipt, { code: "REPORT_NOT_RECEIVED", enabled: true }])).lost).toEqual(["/orders/S1/not-received"]);
  });
});

describe("ReturnRequestView", () => {
  it("标明退的是哪件商品，截止日期写月份缩写（买家自测 2026-12-18）", async () => {
    serve(
      { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility({ deadline: "2027-01-31T08:00:00Z" }) },
      { path: "/api/buyer/v1/orders/S1", body: { orderNo: "S1", lines: [{ itemId: "8", title: "Other" }, { itemId: "9", title: "Ceramic Mug", image: "https://img/mug.jpg" }] } },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect((await screen.findByTestId("return-item")).textContent).toBe("Ceramic Mug");
    expect(screen.getByText(/Jan 3[01], 2027/)).toBeTruthy();
  });

  it("原因按代码取本站语言文案，没有文案的用后端名称；中国站中文与上门取件（cn-#70）", async () => {
    serve({
      path: "/api/buyer/v1/aftersales/eligibility",
      body: eligibility({
        reasons: [
          { code: "NO_LONGER_NEEDED", name: "后端名称", responsibility: "BUYER", requireEvidence: false },
          { code: "X_CUSTOM", name: "Custom reason", responsibility: "BUYER", requireEvidence: false },
        ],
      }),
    });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByRole("option", { name: "No longer needed" })).toBeTruthy();
    expect(screen.getByRole("option", { name: "Custom reason" })).toBeTruthy();
    const zh = createTranslator({ locale: "zh-CN", messages: zhCN, namespace: "lib.aftersale" });
    expect(zh("reason.NO_LONGER_NEEDED")).toBe("不想要了");
    expect(zh("returnMethod.PREPAID_LABEL")).toBe("快递上门取件（无需打印面单）");
  });

  it("服务券：按次退款，提交 uses 与虚拟商品原因（迭代 5 切片 5A）", async () => {
    serve(
      {
        path: "/api/buyer/v1/aftersales/eligibility",
        body: eligibility({
          allowedTypes: ["REFUND_ONLY_SHIPPED"],
          reasons: [{ code: "UNUSED_VOUCHER", name: "I no longer need the remaining uses", responsibility: "BUYER", requireEvidence: false }],
          returnMethods: [],
          giftsToReturn: [],
          virtual: { type: "VOUCHER", refundable: true, maxUses: 3, maxQuantity: "0", amount: { amount: "30.00", currency: "USD" } },
        }),
      },
      { method: "POST", path: "/api/buyer/v1/aftersales", body: { aftersaleNo: "AS7", status: "REFUNDING" } },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByText("Request a refund")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Uses to refund"), { target: { value: "2" } });
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "UNUSED_VOUCHER" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/returns/AS7"));
    const sent = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/aftersales")!;
    expect(sent.body).toMatchObject({ type: "REFUND_ONLY_SHIPPED", items: [{ itemId: "9", uses: 2 }], reasonCode: "UNUSED_VOUCHER" });
  });

  it("选类型、件数、原因与赠品处理，显示估算与面单费，提交后进入售后详情", async () => {
    serve(
      { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility() },
      { method: "POST", path: "/api/buyer/v1/aftersales", body: { aftersaleNo: "AS9", status: "WAIT_BUYER_RETURN" } },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByText("Return for refund")).toBeTruthy();
    // 单选的无障碍名称是文案而不是枚举（E7）
    expect(screen.getByRole("radio", { name: "Return for refund" })).toBeTruthy();
    expect(screen.getByRole("radio", { name: "Print a prepaid label" })).toBeTruthy();
    // 预估取后端按件金额（E21）
    expect(screen.getByTestId("refund-estimate").textContent).toBe("$53.00");
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    expect(await screen.findByText("Please choose a reason.")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "NO_LONGER_NEEDED" } });
    expect(screen.getByText("Return label fee")).toBeTruthy();
    // 赠品只在本行剩余件数全部申请时须处理（cn-#64）
    expect(screen.queryByLabelText("Return the gift")).toBeNull();
    fireEvent.click(screen.getByLabelText("QR code (no printer needed)"));
    fireEvent.change(screen.getByLabelText("Quantity"), { target: { value: "2" } });
    expect((screen.getByLabelText("Return the gift") as HTMLInputElement).checked).toBe(true);
    expect(screen.getByTestId("refund-estimate").textContent).toBe("$106.00");
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/returns/AS9"));
    const sent = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/aftersales")!;
    expect(sent.body).toMatchObject({
      orderNo: "S1",
      type: "RETURN_REFUND",
      items: [{ itemId: "9", quantity: "2" }],
      giftChoices: [{ giftItemId: "77", handling: "RETURN" }],
      reasonCode: "NO_LONGER_NEEDED",
      returnMethod: "QR_CODE",
    });
  });

  it("赠品：保留时预估减去赠品价值；仅退款不寄回时直接按保留扣款；无理由期已过说明只能按质量问题申请（cn-#64）", async () => {
    serve(
      {
        path: "/api/buyer/v1/aftersales/eligibility",
        body: eligibility({ maxQuantity: "1", refundByQuantity: [usd("53.00")], deadlineKind: "QUALITY" }),
      },
      { method: "POST", path: "/api/buyer/v1/aftersales", body: { aftersaleNo: "AS10", status: "REFUNDING" } },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByText(/For defects, you can request until/)).toBeTruthy();
    expect(screen.queryByText(/^Eligible until/)).toBeNull();
    expect(screen.getByTestId("refund-estimate").textContent).toBe("$53.00");
    fireEvent.click(screen.getByLabelText("Keep the gift"));
    expect(screen.getByTestId("refund-estimate").textContent).toBe("$41.00");
    expect(screen.getByTestId("gift-deduction").textContent).toContain("12.00");
    // 已发货仅退款：赠品不寄回，不给选项，按保留扣款
    fireEvent.click(screen.getByRole("radio", { name: "Refund only" }));
    expect(screen.queryByLabelText("Return the gift")).toBeNull();
    expect(screen.getByTestId("gift-kept").textContent).toContain("Filter");
    expect(screen.getByTestId("refund-estimate").textContent).toBe("$41.00");
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "NO_LONGER_NEEDED" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/returns/AS10"));
    const sent = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/aftersales")!;
    expect(sent.body).toMatchObject({ type: "REFUND_ONLY_SHIPPED", giftChoices: [{ giftItemId: "77", handling: "KEEP_DEDUCT" }] });
  });

  it("生鲜的截止写到时分，说明凭照片退款、不用寄回（cn-#145）", async () => {
    serve({
      path: "/api/buyer/v1/aftersales/eligibility",
      body: eligibility({ allowedTypes: ["REFUND_ONLY_SHIPPED"], deadline: "2026-12-30T22:30:00Z", deadlineKind: "QUALITY", qualityHours: 48, giftsToReturn: [] }),
    });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    const text = (await screen.findByText(/request a refund with photos by/)).textContent;
    expect(text).toMatch(/Dec 30, 2026.*2:30/);
    expect(screen.queryByText(/no-reason return window/)).toBeNull();
  });

  it("需要凭证的原因先上传照片；补发与失败提示", async () => {
    serve(
      { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility({ giftsToReturn: [] }) },
      { method: "POST", path: "/api/buyer/v1/aftersales", status: 400, body: { code: "AFTERSALE_WINDOW_EXPIRED", message: "The return window for this item has closed." } },
      { method: "POST", path: "/api/buyer/v1/aftersales/evidence-uploads", body: { fileKey: "aftersale/p.jpg", uploadUrl: "https://s3/put" } },
      { method: "PUT", path: "https://s3/put", status: 200, body: {} },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    fireEvent.click(await screen.findByLabelText("Replacement"));
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "DEFECTIVE" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    expect(await screen.findByText("Please add photos for this reason.")).toBeTruthy();
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [new File(["x"], "p.jpg", { type: "image/jpeg" })] } });
    expect(await screen.findByText("1 file(s) added")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    expect(await screen.findByText("The return window for this item has closed.")).toBeTruthy();
  });

  it("上传期间显示进度并禁用文件选择与提交；第二个失败时第一个仍算已上传（review 2026-12-19）", async () => {
    serve(
      { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility({ giftsToReturn: [] }) },
      { method: "POST", path: "/api/buyer/v1/aftersales/evidence-uploads", body: { fileKey: "aftersale/p.jpg", uploadUrl: "https://s3/put" } },
    );
    // 直传对象存储：第一个成功，第二个由测试放行后失败
    let puts = 0;
    let failSecond: () => void = () => undefined;
    const base = vi.mocked(fetch).getMockImplementation()!;
    vi.mocked(fetch).mockImplementation(async (url, init) => {
      if (init?.method !== "PUT") return base(url, init);
      if (++puts === 1) return new Response(null, { status: 200 });
      await new Promise<void>((resolve) => (failSecond = resolve));
      return new Response(null, { status: 500 });
    });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    await screen.findByText("Return for refund");
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    const submit = screen.getByRole("button", { name: "Submit request" }) as HTMLButtonElement;
    expect(submit.disabled).toBe(false);
    fireEvent.change(input, {
      target: { files: [new File(["x"], "a.jpg", { type: "image/jpeg" }), new File(["y"], "b.jpg", { type: "image/jpeg" })] },
    });
    // 第二个还在传：进度、禁用，第一个已经记入
    await waitFor(() => expect(screen.getByTestId("upload-progress").textContent).toBe("Uploading 2 of 2…"));
    expect(submit.disabled).toBe(true);
    expect(input.disabled).toBe(true);
    expect(await screen.findByText("1 file(s) added")).toBeTruthy();
    await waitFor(() => expect(puts).toBe(2));
    failSecond();
    expect(await screen.findByRole("alert")).toBeTruthy();
    // 失败后：进度消失、恢复可用，第一个仍在
    expect(screen.queryByTestId("upload-progress")).toBeNull();
    expect(submit.disabled).toBe(false);
    expect(input.disabled).toBe(false);
    expect(screen.getByText("1 file(s) added")).toBeTruthy();
    // 预估区的说明文字不再是 <dl> 的直接子元素
    const dl = screen.getByLabelText("Refund estimate");
    expect(dl.tagName).toBe("DL");
    expect([...dl.children].every((c) => c.tagName === "DIV")).toBe(true);
    expect(screen.getByText("Requests within our return policy are approved right away.").parentElement).toBe(dl.parentElement);
  });

  it("不可申请时说明原因；上传失败提示", async () => {
    serve({ path: "/api/buyer/v1/aftersales/eligibility", body: eligibility({ notAllowedReason: "There is already an open request for this item." }) });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByText("There is already an open request for this item.")).toBeTruthy();
    cleanup();
    serve(
      { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility() },
      { method: "POST", path: "/api/buyer/v1/aftersales/evidence-uploads", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "Unsupported file." } },
    );
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    await screen.findByText("Return for refund");
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [new File(["x"], "p.gif", { type: "image/gif" })] } });
    expect(await screen.findByText("Unsupported file.")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/aftersales/eligibility", status: 404, body: { code: "AFTERSALE_ORDER_NOT_FOUND", message: "Order not found." } });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect(await screen.findByText("Order not found.")).toBeTruthy();
  });
});

describe("自提订单的退货与没取到货（cn-#144）", () => {
  const address = (id: string, name: string, isDefault = false) => ({
    id,
    isDefault,
    address: { receiverName: name, line1: "1 Main St", city: "Austin", stateCode: "TX", postalCode: "78701", countryCode: "US" },
  });
  const el = { path: "/api/buyer/v1/aftersales/eligibility", body: eligibility({ pickupAddressRequired: true, giftsToReturn: [], returnMethods: ["PREPAID_LABEL", "BUYER_SELF"] }) };

  it("叫快递上门取件要选地址，缺省用默认地址，提交带 pickupAddressId；自己寄回不用选", async () => {
    serve(el, { path: "/api/buyer/v1/addresses", body: [address("31", "Ann"), address("32", "Bob", true)] }, { method: "POST", path: "/api/buyer/v1/aftersales", body: { aftersaleNo: "AS8", status: "WAIT_AUDIT" } });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    const select = (await screen.findByLabelText("Pickup address for the courier")) as HTMLSelectElement;
    expect(select.value).toBe("32");
    fireEvent.change(select, { target: { value: "31" } });
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "NO_LONGER_NEEDED" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit request" }));
    await waitFor(() => expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ returnMethod: "PREPAID_LABEL", pickupAddressId: "31" }));
  });

  it("没有地址时提示先添加，不能提交", async () => {
    serve(el, { path: "/api/buyer/v1/addresses", body: [] });
    render(<ReturnRequestView orderNo="S1" itemId="9" />);
    expect((await screen.findByRole("link", { name: "add an address" })).getAttribute("href")).toBe("/account/addresses");
    expect((screen.getByRole("button", { name: "Submit request" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("没取到货：不提示找门口，也不给补发", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: { orderNo: "S1", pickup: { status: "DELIVERED" } } });
    render(<NotReceivedView orderNo="S1" />);
    await waitFor(() => expect(screen.queryByLabelText("Send a replacement")).toBeNull());
    expect(screen.queryByText(/Check around your door/)).toBeNull();
    expect(screen.getByRole("button", { name: "Report not received" })).toBeTruthy();
  });
});

describe("NotReceivedView", () => {
  it("选择补发后提交；过早时显示后端提示", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/aftersales/not-received", body: { aftersaleNo: "AS5", status: "REFUNDING" } });
    render(<NotReceivedView orderNo="S1" />);
    fireEvent.click(screen.getByLabelText("Send a replacement"));
    fireEvent.click(screen.getByRole("button", { name: "Report not received" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/returns/AS5"));
    expect(calls.at(-1)?.body).toMatchObject({ orderNo: "S1", preferReship: true });
    cleanup();
    serve({
      method: "POST",
      path: "/api/buyer/v1/aftersales/not-received",
      status: 422,
      body: { code: "AFTERSALE_NOT_RECEIVED_TOO_EARLY", message: "Please wait a little longer. Packages sometimes arrive late." },
    });
    render(<NotReceivedView orderNo="S1" />);
    fireEvent.click(screen.getByLabelText("Refund"));
    fireEvent.click(screen.getByRole("button", { name: "Report not received" }));
    expect(await screen.findByText(/Please wait a little longer/)).toBeTruthy();
  });
});

describe("售后列表与详情", () => {
  it("列表为空与有数据", async () => {
    serve({ path: "/api/buyer/v1/aftersales", body: { items: [], total: 0, page: 1, size: 20 } });
    render(<ReturnsView />);
    expect(await screen.findByText("No returns or refunds")).toBeTruthy();
    cleanup();
    serve({
      path: "/api/buyer/v1/aftersales",
      body: { items: [{ aftersaleNo: "AS1", type: "RETURN_REFUND", status: "REFUNDED", refundTotal: usd("46.50"), firstItemTitle: "Kettle" }], total: 1 },
    });
    render(<ReturnsView />);
    expect(await screen.findByText("Refunded")).toBeTruthy();
    expect(screen.getByText("$46.50")).toBeTruthy();
  });

  it("补发详情与列表不显示退款金额与退款去向（BL-R09）", async () => {
    const base = detail({ refundTo: "Visa •••• 4242" });
    const body = { ...base, returnShipment: undefined, refundFreight: undefined, returnLabelFee: undefined, giftDeduction: undefined,
      summary: { ...base.summary, type: "RESHIP", status: "RESHIPPED", refundTotal: undefined, applyAmount: usd("0.00") } };
    serve({ path: "/api/buyer/v1/aftersales/AS1", body });
    render(<ReturnDetailView aftersaleNo="AS1" />);
    expect(await screen.findByRole("heading", { name: "Replacement shipped" })).toBeTruthy();
    expect(screen.queryByTestId("refund-to")).toBeNull();
    expect(screen.queryByText("$0.00")).toBeNull();
    cleanup();
    serve({
      path: "/api/buyer/v1/aftersales",
      body: { items: [{ aftersaleNo: "AS2", type: "RESHIP", status: "RESHIPPED", applyAmount: usd("0.00"), firstItemTitle: "Mug" }], total: 1 },
    });
    render(<ReturnsView />);
    expect(await screen.findByText("Mug")).toBeTruthy();
    expect(screen.queryByText("$0.00")).toBeNull();
  });

  it("详情：进度、扣减、打印标签、撤销与联系客服", async () => {
    const open = vi.fn();
    vi.stubGlobal("open", open);
    serve(
      { path: "/api/buyer/v1/aftersales/AS1", body: detail({ refundTo: "Wechat Pay" }) },
      { path: "/api/buyer/v1/aftersales/AS1/return-label", body: { labelUrl: "https://labels/AS1.pdf" } },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS1/cancel", body: { aftersaleNo: "AS1", status: "CLOSED" } },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS1/escalate", body: { caseNo: "CS1" } },
    );
    render(<ReturnDetailView aftersaleNo="AS1" />);
    expect(await screen.findByText("Approved · ship your return")).toBeTruthy();
    expect(screen.getByText("Return label fee")).toBeTruthy();
    expect(screen.getByText("Gift not returned")).toBeTruthy();
    // 退款去向（迭代 5 切片 5E）：原路退回的支付方式
    expect(screen.getByTestId("refund-to").textContent).toBe("Refund toWeChat Pay");
    expect(screen.getByRole("link", { name: "Show QR code at the carrier" })).toBeTruthy();
    // 凭证为短时签名链接（迭代 4 #121）
    expect(screen.getByRole("link", { name: "Photo 1" }).getAttribute("href")).toContain("X-Amz-Signature=");
    // 时间线动作按文案映射、不露内部码；未知动作通用兜底（E5）
    const history = screen.getByLabelText("Timeline");
    expect(history.textContent).toContain("Request approved");
    expect(history.textContent).toContain("Request not approved — Item shows signs of use");
    expect(history.textContent).toContain("Request updated");
    expect(history.textContent).not.toMatch(/APPROVE|REJECT|SOMETHING_NEW/);
    fireEvent.click(screen.getByRole("button", { name: "Print return label" }));
    await waitFor(() => expect(open).toHaveBeenCalledWith("https://labels/AS1.pdf", "_blank", "noopener"));
    fireEvent.click(screen.getByRole("button", { name: "Contact support" }));
    expect(await screen.findByText("Our support team will contact you.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Cancel request" }));
    expect(await screen.findByText("Your request was canceled.")).toBeTruthy();
  });

  it("中国站预付退货：显示快递上门取件，不给打印面单；未出运单号时提示预约中（C4-2c）", async () => {
    const CN = { ...DEFAULT_SITE_PARAMS, country: "CN", currency: "CNY", locale: "zh-CN", businessZone: "Asia/Shanghai" };
    serve({ path: "/api/buyer/v1/aftersales/AS1", body: detail() });
    render(
      <SiteParamsProvider value={CN}>
        <ReturnDetailView aftersaleNo="AS1" />
      </SiteParamsProvider>,
    );
    expect(await screen.findByRole("heading", { name: "Courier pickup" })).toBeTruthy();
    expect(screen.getByTestId("pickup-hint").textContent).toContain("A courier will contact you");
    expect(screen.queryByRole("button", { name: "Print return label" })).toBeNull();
    cleanup();
    serve({ path: "/api/buyer/v1/aftersales/AS1", body: detail({ returnShipment: { method: "PREPAID_LABEL" } }) });
    render(
      <SiteParamsProvider value={CN}>
        <ReturnDetailView aftersaleNo="AS1" />
      </SiteParamsProvider>,
    );
    expect((await screen.findByTestId("pickup-hint")).textContent).toContain("booking a courier pickup");
  });

  it("自己寄回时显示寄到哪里", async () => {
    const returnAddress = { name: "Li Lei", phone: "13800000000", country: "CN", region: "浙江省", city: "杭州市", line1: "文一路 1 号" };
    serve({ path: "/api/buyer/v1/aftersales/AS1", body: detail({ returnShipment: { method: "BUYER_SELF" }, returnAddress }) });
    render(<ReturnDetailView aftersaleNo="AS1" />);
    expect((await screen.findByTestId("return-address")).textContent).toBe("Send it to: Li Lei，浙江省 杭州市 文一路 1 号 13800000000");
  });

  it("已取消且未寄出：不列退款与作废面单；有扣减时展示验收说明（买家自测 2026-12-18）", async () => {
    serve({ path: "/api/buyer/v1/aftersales/AS1", body: detail({ summary: { ...detail().summary, status: "CLOSED" }, actions: [] }) });
    render(<ReturnDetailView aftersaleNo="AS1" />);
    await screen.findByRole("heading", { level: 1 });
    expect(screen.queryByText(/9400/)).toBeNull();
    expect(screen.queryByTestId("refund-to")).toBeNull();
    expect(screen.getAllByText(/Nov 1, 2026, \d{1,2}:00 (AM|PM)/).length).toBeGreaterThan(0);
    cleanup();
    serve({
      path: "/api/buyer/v1/aftersales/AS1",
      body: detail({ summary: { ...detail().summary, status: "RECEIVED" }, returnShipment: { method: "PREPAID_LABEL", inspectResult: "DEFECTIVE", inspectRemark: "Scratched lid" } }),
    });
    render(<ReturnDetailView aftersaleNo="AS1" />);
    expect(await screen.findByText(/Scratched lid/)).toBeTruthy();
  });

  it("详情：自寄填写运单、丢件选择、标签未就绪与失败提示", async () => {
    serve(
      {
        path: "/api/buyer/v1/aftersales/AS2",
        body: detail({
          returnShipment: { method: "BUYER_SELF", inspectResult: "RESELLABLE", inspectRemark: "ok", signedAt: "2026-11-02T00:00:00Z" },
          actions: ["SUBMIT_RETURN", "DOWNLOAD_LABEL", "CHOOSE_RESOLUTION"],
        }),
      },
      { path: "/api/buyer/v1/aftersales/AS2/return-label", body: null },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS2/return-shipment", status: 400, body: { code: "AFTERSALE_TRACKING_INVALID", message: "The tracking number is invalid or already used." } },
    );
    render(<ReturnDetailView aftersaleNo="AS2" />);
    // 完好可二次销售时不展示仓库验收说明（买家自测 2026-12-18）
    expect(await screen.findByText("Inspection: Passed")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Choose refund or replacement" }).getAttribute("href")).toBe("/orders/S1/not-received");
    fireEvent.change(screen.getByLabelText("Carrier"), { target: { value: "UPS" } });
    fireEvent.change(screen.getByLabelText("Tracking number"), { target: { value: "1Z" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit tracking" }));
    expect(await screen.findByText("The tracking number is invalid or already used.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Print return label" }));
    expect(await screen.findByText(/Your label is being created/)).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/aftersales/AS3", status: 404, body: { code: "AFTERSALE_NOT_FOUND", message: "Return or refund request not found." } });
    render(<ReturnDetailView aftersaleNo="AS3" />);
    expect(await screen.findByText("Return or refund request not found.")).toBeTruthy();
  });

  it("自寄运单：快递公司按站点从服务端取（中国站顺丰等，cn-#35），提交所选代码", async () => {
    serve(
      {
        path: "/api/buyer/v1/aftersales/AS7",
        body: detail({ returnShipment: { method: "BUYER_SELF" }, actions: ["SUBMIT_RETURN"] }),
      },
      { path: "/api/buyer/v1/carriers", body: [{ code: "SF", name: "顺丰速运" }, { code: "ZTO", name: "中通快递" }] },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS7/return-shipment", body: { aftersaleNo: "AS7", status: "WAIT_SELLER_RECEIVE" } },
    );
    render(<ReturnDetailView aftersaleNo="AS7" />);
    expect(await screen.findByRole("option", { name: "顺丰速运" })).toBeTruthy();
    expect(screen.queryByRole("option", { name: "USPS" })).toBeNull();
    // 原缺省 USPS 不在本站列表里：改选服务端第一家
    expect((screen.getByLabelText("Carrier") as HTMLSelectElement).value).toBe("SF");
    fireEvent.change(screen.getByLabelText("Carrier"), { target: { value: "ZTO" } });
    fireEvent.change(screen.getByLabelText("Tracking number"), { target: { value: "7300000000001" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit tracking" }));
    expect(await screen.findByText("Thanks! We'll track your return.")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/AS7/return-shipment"))?.body).toMatchObject({ carrierCode: "ZTO", trackingNo: "7300000000001" });
  });

  it("首扫即退：已退款但仓库未签收时“Received”不高亮（E6）", async () => {
    serve({
      path: "/api/buyer/v1/aftersales/AS6",
      body: detail({
        summary: { aftersaleNo: "AS6", orderNo: "S1", type: "RETURN_REFUND", status: "REFUNDED", refundTotal: usd("53.00"), firstItemTitle: "Kettle" },
        returnShipment: { method: "PREPAID_LABEL", shippedAt: "2026-11-02T00:00:00Z", inspectResult: "SOMETHING_NEW" },
        actions: [],
      }),
    });
    render(<ReturnDetailView aftersaleNo="AS6" />);
    const steps = await screen.findByLabelText("Return progress");
    const item = (name: string) => Array.from(steps.querySelectorAll("li")).find((li) => li.textContent === name)!;
    expect(item("In transit").dataset.done).toBe("true");
    expect(item("Received").dataset.done).toBeUndefined();
    expect(item("Refunded").dataset.done).toBe("true");
    expect(item("Refunded").getAttribute("aria-current")).toBe("step");
    expect(screen.getByText("Inspection: Inspected")).toBeTruthy();
  });

  it("面单生成失败（变更 iteration-5 #711）：提示可改自寄并显示自寄表单；暂时失败提示稍后自动重试", async () => {
    const failed = { method: "PREPAID_LABEL", shipBy: "2026-12-01T00:00:00Z", labelIssue: "FAILED" };
    serve(
      { path: "/api/buyer/v1/aftersales/AS4", body: detail({ returnShipment: failed, actions: ["CANCEL", "SUBMIT_RETURN", "ESCALATE"] }) },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS4/return-shipment", body: { aftersaleNo: "AS4", status: "WAIT_SELLER_RECEIVE" } },
    );
    render(<ReturnDetailView aftersaleNo="AS4" />);
    expect(await screen.findByText(/We couldn't create a prepaid return label/)).toBeTruthy();
    // 预付面单方式下也能改自寄
    fireEvent.change(screen.getByLabelText("Tracking number"), { target: { value: "9400111" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit tracking" }));
    expect(await screen.findByText("Thanks! We'll track your return.")).toBeTruthy();
    cleanup();
    serve({
      path: "/api/buyer/v1/aftersales/AS5",
      body: detail({ returnShipment: { method: "PREPAID_LABEL", labelIssue: "RETRYING" }, actions: ["CANCEL", "SUBMIT_RETURN"] }),
    });
    render(<ReturnDetailView aftersaleNo="AS5" />);
    expect(await screen.findByText(/We'll try again shortly/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "Submit tracking" })).toBeTruthy();
  });
});

describe("售后路由页面", () => {
  it("需要登录：先显示骨架屏；退货页缺少商品参数给出返回入口", async () => {
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
    render(<ReturnsPage />);
    render(await ReturnDetailPage({ params: Promise.resolve({ aftersaleNo: "AS1" }) }));
    render(await ReturnRequestPage({ params: Promise.resolve({ orderNo: "S1" }), searchParams: Promise.resolve({ item: "9" }) }));
    render(await NotReceivedPage({ params: Promise.resolve({ orderNo: "S1" }) }));
    expect(screen.getAllByRole("status", { name: "Loading" }).length).toBeGreaterThan(3);
    render(await ReturnRequestPage({ params: Promise.resolve({ orderNo: "S1" }), searchParams: Promise.resolve({}) }));
    expect(screen.getByRole("link", { name: "your order" }).getAttribute("href")).toBe("/orders/S1");
  });
});

describe("售后历史去重（UAT 复核，变更 iteration-5 #764）", () => {
  it("相邻同一动作、无正文且同一分钟只显示一条；有正文、不同分钟、不相邻的保留", () => {
    const at = "2026-11-13T01:44:23.582Z";
    const out = collapseRepeats([
      { action: "RETURN_SCANNED", at },
      { action: "RETURN_SCANNED", at: "2026-11-13T01:44:23.588Z" },
      { action: "REFUND_REQUESTED", at },
      { action: "RETURN_SCANNED", at: "2026-11-13T01:44:30.000Z" },
      { action: "NEGOTIATE", at, content: "a" },
      { action: "NEGOTIATE", at, content: "b" },
      { action: "REFUND_REQUESTED", at: "2026-11-13T01:46:00.000Z" },
      { action: "REFUND_REQUESTED", at: "2026-11-13T01:47:00.000Z" },
    ]);
    expect(out.map((l) => `${l.action}${l.content ?? ""}`)).toEqual([
      "RETURN_SCANNED", "REFUND_REQUESTED", "RETURN_SCANNED", "NEGOTIATEa", "NEGOTIATEb", "REFUND_REQUESTED", "REFUND_REQUESTED",
    ]);
    expect(collapseRepeats(undefined)).toEqual([]);
  });
});
