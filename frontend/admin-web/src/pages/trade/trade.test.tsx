import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { OrdersPage, RemarksCard, adminSubText } from "./OrdersPage";
import { useLocation } from "react-router";

/** 把当前地址的查询串显示出来，供断言。 */
function LocationProbe() {
  return <span data-testid="search">{useLocation().search}</span>;
}
import { PurchaseLimitPanel } from "./PurchaseLimitPanel";

const page = {
  items: [
    { orderNo: "S1", parentOrderNo: "P1", status: "WAIT_SHIP", buyerMasked: "t***@example.test", itemCount: 2, payAmount: { amount: "166.21", currency: "USD" }, createdAt: "2026-11-01T10:00:00Z" },
  ],
  total: 1,
  page: 1,
  size: 20,
};
const detail = {
  orderNo: "S1",
  parentOrderNo: "P1",
  status: "WAIT_SHIP",
  statusText: "待发货",
  receiver: { name: "A***", phone: "***0100", address: "***", state: "TX", zip: "733**" },
  lines: [{ itemId: "9", itemType: "GOODS", title: "Air Purifier", saleAttrs: ["White"], unitPrice: { amount: "129.00", currency: "USD" }, quantity: "1", payAmount: { amount: "138.35", currency: "USD" } }],
  price: { itemAmount: { amount: "148.99", currency: "USD" }, freight: { amount: "5.99", currency: "USD" }, shippingDiscount: { amount: "5.99", currency: "USD" }, tax: { amount: "11.23", currency: "USD" }, payAmount: { amount: "160.22", currency: "USD" } },
  paymentMethodBrief: "Visa •••• 4242",
  payDeadline: "2026-11-01T10:15:00Z",
  closeReason: "PAY_TIMEOUT",
  actions: [],
};
const logs = [
  { event: "CREATE", to: "WAIT_PAY", operatorType: "BUYER", at: "2026-11-01T10:00:00Z" },
  { event: "PAY", from: "WAIT_PAY", to: "WAIT_SHIP", operatorType: "SYSTEM", at: "2026-11-01T10:01:00Z" },
];

describe("交易后台", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("有第三方商家时显示商家列，可按商家筛选（变更 iteration-5 #1067）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/orders/search", body: { ...page, items: page.items.map((o) => ({ ...o, sellerId: "7" })) } },
      { path: "/api/admin/v1/orders/S1/remarks", body: [] },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: { ...detail, sellerId: "7" } },
      { path: "/api/admin/v1/merchant/seller-options", body: [{ sellerId: "7", name: "Mug House" }] },
    );
    renderPage(<OrdersPage />);
    expect(await screen.findByText("Mug House")).toBeTruthy();
    fireEvent.mouseDown(await screen.findByLabelText("商家"));
    fireEvent.click(await screen.findByTitle("自营"));
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() =>
      expect(calls.some((c) => c.path === "/api/admin/v1/orders/search" && (c.body as { sellerId?: string })?.sellerId === "1")).toBe(true),
    );
    expect(screen.getByRole("link", { name: /导出 CSV/ }).getAttribute("href")).toContain("sellerId=1");
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    await waitFor(() => expect(screen.getAllByText("Mug House").length).toBeGreaterThan(1));
  });

  it("订单详情展示 FTC 延迟通知的同意状态与来源（变更 iteration-5 #175）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
      {
        path: "/api/admin/v1/fulfillment/orders/S1/delay-notices",
        body: [
          { deliveryNo: "DL1", seq: 1, originalShipBy: "2026-12-09", newShipBy: "2026-12-16", consentRequired: false, consentDeadlineAt: "2026-12-12T08:00:00Z", outcome: "CONSENTED", respondedAt: "2026-12-10T08:00:00Z", responseSource: "BUYER_LOGIN" },
          { deliveryNo: "DL1", seq: 2, originalShipBy: "2026-12-16", newShipBy: "2026-12-23", consentRequired: true, consentDeadlineAt: "2026-12-17T07:59:59Z", outcome: "AUTO_CANCELED", respondedAt: "2026-12-17T08:05:00Z", responseSource: "SYSTEM" },
        ],
      },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    expect(await screen.findByText("FTC 延迟通知")).toBeTruthy();
    expect(screen.getByText("买家明确同意")).toBeTruthy();
    expect(screen.getByText("未同意，系统取消")).toBeTruthy();
    expect(screen.getByText("登录后回复")).toBeTruthy();
    expect(screen.getByText("系统")).toBeTruthy();
  });

  it("订单查询：按条件查询，详情含脱敏收货人、金额与状态日志", async () => {
    serve(
      { path: "/api/admin/v1/orders/S1/remarks", body: [] },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    expect(await screen.findByText("t***@example.test")).toBeTruthy();
    expect(screen.getByText("$166.21")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("订单号"), { target: { value: "P261230137314" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() =>
      expect(calls.some((c) => c.path === "/api/admin/v1/orders/search" && (c.body as { orderNo?: string })?.orderNo === "P261230137314")).toBe(true),
    );

    // 重新查询时列表先清空，等结果回来再点
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    expect(await screen.findByText("Visa •••• 4242")).toBeTruthy();
    expect(screen.getByText(/A\*\*\*/)).toBeTruthy();
    expect(screen.getByText("PAY_TIMEOUT")).toBeTruthy();
    expect(await screen.findByText(/PAY WAIT_PAY → WAIT_SHIP/)).toBeTruthy();
    // 运费优惠单独列出（变更 iteration-5 #697）
    expect(screen.getByText("运费优惠")).toBeTruthy();
    expect(screen.getByText("-$5.99")).toBeTruthy();
    // 行类型显示中文，不显示 GOODS（cn-trial 复测）
    expect(screen.queryByText("GOODS")).toBeNull();
  });

  it("中国站订单详情不显示州规定费用；美国站照常（cn-trial 走查 #24）", async () => {
    for (const siteCountry of ["US", "CN"]) {
      serve(
        { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"], siteCountry } },
        { path: "/api/admin/v1/orders/S1/remarks", body: [] },
        { path: "/api/admin/v1/orders/S1/logs", body: logs },
        { path: "/api/admin/v1/orders/S1", body: detail },
        { method: "POST", path: "/api/admin/v1/orders/search", body: page },
      );
      const { unmount } = renderPage(<OrdersPage />);
      fireEvent.click(await screen.findByRole("button", { name: "S1" }));
      expect(await screen.findByText("运费优惠")).toBeTruthy();
      await waitFor(() => expect(screen.queryByText("州规定费用") === null).toBe(siteCountry === "CN"));
      unmount();
    }
  });

  it("财务只读：能看备注，没有添加入口（变更 iteration-5 #322）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "5", permissions: ["trade:order:read"] } },
      { path: "/api/admin/v1/orders/S1/remarks", body: [{ id: "1", operatorId: "7", content: "Called buyer", createdAt: "2026-11-01T00:00:00Z" }] },
    );
    renderPage(<RemarksCard orderNo="S1" />);
    expect(await screen.findByText(/Called buyer/)).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByLabelText("新备注")).toBeNull();
  });

  it("内部备注与导出 CSV（iteration-4 #336）：导出链接带当前筛选；添加备注后刷新列表", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: "/api/admin/v1/orders/S1/remarks", body: { id: "2", operatorId: "7", content: "Gift wrap", createdAt: "2026-11-02T10:00:00Z" } },
      { path: "/api/admin/v1/orders/S1/remarks", body: [{ id: "1", operatorId: "7", content: "Called buyer", createdAt: "2026-11-01T10:00:00Z" }] },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    expect(await screen.findByText("t***@example.test")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("订单号"), { target: { value: "P261230137314" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() =>
      expect(screen.getByRole("link", { name: /导出 CSV/ }).getAttribute("href")).toBe("/api/admin/v1/orders.csv?orderNo=P261230137314"),
    );

    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    expect(await screen.findByText(/Called buyer/)).toBeTruthy();
    // 订单详情分页签（变更 5-#798），备注在“内部备注”页签
    fireEvent.click(screen.getByRole("tab", { name: "内部备注" }));
    fireEvent.change(screen.getByLabelText("新备注"), { target: { value: "Gift wrap" } });
    fireEvent.click(screen.getByRole("button", { name: /添\s*加/ }));
    await waitFor(() =>
      expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/orders/S1/remarks"))).toBe(true),
    );
  });

  it("订单查询：带参数进入即按参数查询，表单回显，详情按参数打开（外部 review 2026-12-19）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"], siteBusinessZone: "America/Los_Angeles" } },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
    );
    renderPage(<OrdersPage />, "/orders?status=WAIT_SHIP&product=purifier&tag=plat.test&from=2026-12-01&to=2026-12-02&page=2&detail=S1");
    await waitFor(() => {
      const body = calls.filter((c) => c.path === "/api/admin/v1/orders/search").at(-1)?.body as Record<string, unknown>;
      expect(body).toMatchObject({
        statuses: ["WAIT_SHIP"],
        product: "purifier",
        tag: "plat.test",
        // 业务日（洛杉矶，冬令时 UTC-8）：12-01 0 点到 12-03 0 点（不含）
        createdFrom: "2026-12-01T08:00:00.000Z",
        createdTo: "2026-12-03T08:00:00.000Z",
        page: 2,
      });
    });
    expect((screen.getByLabelText("商品") as HTMLInputElement).value).toBe("purifier");
    expect(calls.some((c) => c.path === "/api/admin/v1/orders/S1")).toBe(true);
  });

  it("订单查询：改筛选后地址栏更新；买家邮箱不进地址栏（外部 review 2026-12-19）", async () => {
    serve({ method: "POST", path: "/api/admin/v1/orders/search", body: page });
    renderPage(
      <>
        <OrdersPage />
        <LocationProbe />
      </>,
      "/orders?page=3",
    );
    await screen.findByRole("button", { name: "S1" });
    fireEvent.change(screen.getByLabelText("订单号"), { target: { value: " 7314 " } });
    fireEvent.change(screen.getByLabelText("买家邮箱"), { target: { value: "buyer@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    // 页码回到第 1 页（不写进地址）；邮箱只在请求体
    await waitFor(() => expect(screen.getByTestId("search").textContent).toBe("?orderNo=7314"));
    await waitFor(() => {
      const body = calls.filter((c) => c.path === "/api/admin/v1/orders/search").at(-1)?.body as Record<string, unknown>;
      expect(body).toMatchObject({ orderNo: "7314", buyerEmail: "buyer@example.test", page: 1 });
    });
    fireEvent.click(screen.getByRole("button", { name: "S1" }));
    await waitFor(() => expect(screen.getByTestId("search").textContent).toBe("?orderNo=7314&detail=S1"));
  });

  it("买家列显示头像，优先显示昵称；没有昵称和邮箱时用 ID 后 4 位，不显示整串 ID（变更 5-#1076）", async () => {
    const row = page.items[0];
    serve({
      method: "POST",
      path: "/api/admin/v1/orders/search",
      body: {
        ...page,
        items: [
          { ...row, buyerId: "1998877665544332211", buyerNickname: "小满", buyerAvatarUrl: "https://img.example.test/assets/avatar/a.jpg" },
          { ...row, orderNo: "S2", buyerId: "1998877665544335678", buyerMasked: "user#1998877665544335678" },
        ],
      },
    });
    const { container } = renderPage(<OrdersPage />);
    expect(await screen.findByText("小满")).toBeTruthy();
    expect(container.querySelector("img")?.getAttribute("src")).toBe("https://img.example.test/assets/avatar/a.jpg");
    expect(screen.getByText("t***@example.test")).toBeTruthy();
    expect(screen.getByText("买家 5678")).toBeTruthy();
    expect(screen.queryByText(/1998877665544335678/)).toBeNull();
  });

  it("订单号少于 4 位时提示、不查询；旧链接的父单号回填到同一个输入框，再查询时并入订单号（变更 5-#1075）", async () => {
    serve({ method: "POST", path: "/api/admin/v1/orders/search", body: page });
    renderPage(
      <>
        <OrdersPage />
        <LocationProbe />
      </>,
      "/orders?parentOrderNo=P261230137314",
    );
    await screen.findByRole("button", { name: "S1" });
    const searches = () => calls.filter((c) => c.path === "/api/admin/v1/orders/search");
    expect(searches().at(-1)?.body).toMatchObject({ parentOrderNo: "P261230137314" });
    const input = screen.getByLabelText("订单号") as HTMLInputElement;
    expect(input.value).toBe("P261230137314");
    for (const short of ["731", "S73"]) {
      fireEvent.change(input, { target: { value: short } });
      fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
      expect(await screen.findByText("至少输入 4 位数字")).toBeTruthy();
    }
    expect(searches()).toHaveLength(1);
    fireEvent.change(input, { target: { value: "s261230" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() => expect(screen.getByTestId("search").textContent).toBe("?orderNo=s261230"));
    expect(searches().at(-1)?.body).toMatchObject({ orderNo: "s261230" });
    expect((searches().at(-1)?.body as Record<string, unknown>).parentOrderNo).toBeUndefined();
  });

  it("订单查询按买家邮箱（放请求体）、商品与下单日期筛选；导出用解析出的买家 id，商品列显示摘要（后台验收 D3）", async () => {
    const withSummary = { ...page, items: [{ ...page.items[0], itemSummary: "Air Purifier" }], buyerUserId: "77" };
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"], siteBusinessZone: "America/Los_Angeles" } },
      { method: "POST", path: "/api/admin/v1/orders/search", body: withSummary },
    );
    renderPage(<OrdersPage />);
    expect(await screen.findByText("Air Purifier")).toBeTruthy();
    expect(screen.getByText(/等 2 行/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("买家邮箱"), { target: { value: " Buyer@Example.test " } });
    fireEvent.change(screen.getByLabelText("商品"), { target: { value: "purifier" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() => {
      const body = calls.filter((c) => c.path === "/api/admin/v1/orders/search").at(-1)?.body as Record<string, unknown>;
      expect(body.buyerEmail).toBe("Buyer@Example.test");
      expect(body.product).toBe("purifier");
    });
    expect(calls.every((c) => !c.path.includes("Example.test"))).toBe(true);
    await waitFor(() =>
      expect(screen.getByRole("link", { name: /导出 CSV/ }).getAttribute("href")).toBe("/api/admin/v1/orders.csv?userId=77&product=purifier"),
    );
  });

  it("邮箱查无此人时不能导出（导出不带邮箱，避免导出全部订单）", async () => {
    serve({ method: "POST", path: "/api/admin/v1/orders/search", body: { items: [], total: 0, page: 1, size: 20 } });
    renderPage(<OrdersPage />);
    fireEvent.change(await screen.findByLabelText("买家邮箱"), { target: { value: "nobody@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() => expect(screen.getByRole("button", { name: /导出 CSV/ }).hasAttribute("disabled")).toBe(true));
  });

  it("限购：读取当前规则，保存单笔与每人周期上限", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/purchase-limits", body: { id: "5" } },
      { path: "/api/admin/v1/purchase-limits", body: [{ id: "5", scope: "OFFER", scopeId: "7001", perOrderMax: "3", perBuyerMax: "2", window: "DAY", hot: true, status: "ACTIVE" }] },
    );
    renderPage(<PurchaseLimitPanel offerId="7001" />);
    expect(await screen.findByText("热门", { selector: ".ant-tag" })).toBeTruthy();
    expect(screen.getAllByText("每天").length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole("button", { name: /保存限购/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toMatchObject({
      id: "5",
      scope: "OFFER",
      scopeId: "7001",
      perOrderMax: "3",
      perBuyerMax: "2",
      window: "DAY",
      hot: true,
    });
  });

  it("限购：保存失败提示原因；未设置时说明全站默认", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/purchase-limits", status: 400, body: { code: "TRADE_LIMIT_RULE_INVALID", message: "Set a per-order or per-customer limit." } },
      { path: "/api/admin/v1/purchase-limits", body: [] },
    );
    renderPage(<PurchaseLimitPanel offerId="7002" />);
    expect(await screen.findByText("未设置（按全站默认单笔 10 件）")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /保存限购/ }));
    expect(await screen.findByText("Set a per-order or per-customer limit.")).toBeTruthy();
  });

  const opsDetail = (actions: { code: string; enabled: boolean; reason?: string }[], status = "WAIT_SHIP") => ({
    ...detail,
    status,
    closeReason: undefined,
    subText: "Cancellation requested",
    timeline: [{ label: "Paid", at: "2026-11-01T10:01:00Z" }],
    actions,
  });

  it("运营操作：按后端判定展示按钮，不可用显示原因；代取消必须填原因", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["trade:order:operate"] } },
      { method: "POST", path: "/api/admin/v1/orders/S1/cancel", status: 204 },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      {
        path: "/api/admin/v1/orders/S1",
        body: opsDetail([
          { code: "CANCEL_BY_OPS", enabled: true },
          { code: "MODIFY_ADDRESS", enabled: false, reason: "A cancellation or return is already in progress." },
        ]),
      },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    const cancel = await screen.findByRole("button", { name: "代取消" });
    expect((screen.getByRole("button", { name: "代改地址" }) as HTMLButtonElement).disabled).toBe(true);
    // 买家端英文副标题与时间线标签按中文显示（后台验收 2026-12-18）
    expect(screen.getByText("取消处理中")).toBeTruthy();
    expect(screen.getByText("付款")).toBeTruthy();
    fireEvent.click(cancel);
    fireEvent.click(await screen.findByRole("button", { name: /确\s*认/ }));
    expect(await screen.findByText("请填写原因")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "Buyer called" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/S1/cancel"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/S1/cancel"))!.body).toEqual({ reason: "Buyer called" });
  });

  it("中国站不显示代改地址（表单只支持美国地址，变更 iteration-5 #1048）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["trade:order:operate"], siteCountry: "CN" } },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: opsDetail([{ code: "CANCEL_BY_OPS", enabled: true }, { code: "MODIFY_ADDRESS", enabled: true }]) },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    expect(await screen.findByRole("button", { name: "代取消" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "代改地址" })).toBeNull();
  });

  it("运营操作：延后完成带天数；代为完成失败提示原因；强制关单", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: "/api/admin/v1/orders/S1/postpone-completion", status: 204 },
      { method: "POST", path: "/api/admin/v1/orders/S1/complete", status: 422, body: { code: "TRADE_ACTION_NOT_ALLOWED", message: "Completion is on hold." } },
      { method: "POST", path: "/api/admin/v1/orders/S1/force-close", status: 204 },
      { path: "/api/admin/v1/settlement/ledger/revenue-recognition", status: 404, body: { code: "SETTLE_JOURNAL_NOT_FOUND", message: "Journal entry not found." } },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      {
        path: "/api/admin/v1/orders/S1",
        body: opsDetail(
          [
            { code: "COMPLETE_BY_OPS", enabled: true },
            { code: "POSTPONE_COMPLETION", enabled: true },
            { code: "FORCE_CLOSE", enabled: true },
          ],
          "SHIPPED",
        ),
      },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    fireEvent.click(await screen.findByRole("button", { name: "延后完成" }));
    fireEvent.change(await screen.findByLabelText("原因"), { target: { value: "Carrier delay" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/postpone-completion"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/postpone-completion"))!.body).toEqual({ days: 3, reason: "Carrier delay" });
    await waitFor(() => expect(screen.queryByLabelText("延后天数")).toBeNull());
    fireEvent.click(screen.getByRole("button", { name: "代为完成" }));
    fireEvent.change(await screen.findByLabelText("原因"), { target: { value: "Buyer confirmed" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    expect(await screen.findByText("Completion is on hold.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /取\s*消/ }));
    fireEvent.click(screen.getByRole("button", { name: "强制关单" }));
    fireEvent.change(await screen.findByLabelText("原因"), { target: { value: "Fraud" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/force-close"))).toBe(true));
  });

  it("代改地址：试算显示差额与不可改原因，确认时带地址版本与原因", async () => {
    const receiver = { name: "Ann", line1: "9 Elm St", city: "Dallas", state: "TX", zip: "75201" };
    let previewBody: unknown = { modifiable: false, reasonCode: "FEE_INCREASED", diffs: [], addressVersion: 1, remainingChanges: 2 };
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["trade:order:operate"] } },
      { method: "POST", path: "/api/admin/v1/orders/parents/P1/address-change/preview", get body() { return previewBody; } },
      { method: "POST", path: "/api/admin/v1/orders/parents/P1/address-change", body: { changeNo: "AC1", addressVersion: 2, refundAmount: { amount: "1.20", currency: "USD" } } },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: opsDetail([{ code: "MODIFY_ADDRESS", enabled: true }]) },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    fireEvent.click(await screen.findByRole("button", { name: "代改地址" }));
    for (const [label, value] of [["收件人", receiver.name], ["地址行 1", receiver.line1], ["城市", receiver.city], ["州", receiver.state], ["邮编", receiver.zip]]) {
      fireEvent.change(await screen.findByLabelText(label), { target: { value } });
    }
    fireEvent.click(screen.getByRole("button", { name: /试\s*算/ }));
    expect(await screen.findByText(/费用增加/)).toBeTruthy();
    previewBody = { modifiable: true, diffs: [], refundAmount: { amount: "1.20", currency: "USD" }, newLatestDelivery: "2026-12-09", addressVersion: 1, remainingChanges: 2 };
    fireEvent.click(screen.getByRole("button", { name: /试\s*算/ }));
    expect(await screen.findByText("$1.20")).toBeTruthy();
    expect(screen.getByText("2026-12-09")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "Buyer called" } });
    fireEvent.click(screen.getByRole("button", { name: /确认修改/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/address-change"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/address-change"))!.body).toMatchObject({
      expectedVersion: 1,
      reason: "Buyer called",
      receiver: { line1: "9 Elm St", state: "TX", zip: "75201" },
    });
  });

  it("没有运营权限时不显示操作", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["trade:order:read"] } },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: opsDetail([{ code: "CANCEL_BY_OPS", enabled: true }]) },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    expect(await screen.findByText("Visa •••• 4242")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "代取消" })).toBeNull();
  });
});

describe("订单详情：查看支付风控（决定 A1 后续）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const routes = (permissions: string[]) =>
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions } },
      { path: "/api/admin/v1/orders/S1/remarks", body: [] },
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
      { method: "POST", path: "/api/admin/v1/orders/search", body: page },
    );

  it("有 payment:read 时显示链接，带父单号跳到支付单页签", async () => {
    routes(["trade:order:read", "payment:read"]);
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    const link = await screen.findByRole("link", { name: "查看支付风控" });
    expect(link.getAttribute("href")).toBe("/payment/ops?tab=orders&keyword=P1");
  });

  it("没有 payment:read 时不显示链接", async () => {
    routes(["trade:order:read"]);
    renderPage(<OrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "S1" }));
    await screen.findByText("订单 S1");
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByRole("link", { name: "查看支付风控" })).toBeNull();
  });
});

describe("订单副标题（后台显示）", () => {
  it("待支付不显示，已知英文换中文，预计送达保留日期", () => {
    expect(adminSubText("Complete payment by the deadline or the order will be canceled.", "WAIT_PAY")).toBeUndefined();
    expect(adminSubText("Partially refunded", "COMPLETED")).toBe("部分退款");
    expect(adminSubText("Arrives by Dec 31, 2026", "WAIT_SHIP")).toBe("预计送达：Dec 31, 2026 前");
    expect(adminSubText("Arrives Dec 24 – Dec 31, 2026", "WAIT_SHIP")).toBe("预计送达：Dec 24 – Dec 31, 2026");
    expect(adminSubText("部分退款", "COMPLETED")).toBe("部分退款");
    expect(adminSubText(undefined, "COMPLETED")).toBeUndefined();
  });
});
