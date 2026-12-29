import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MENU, filterMenu } from "../../menu";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { AftersalePage } from "./AftersalePage";
import { fmt } from "./aftersaleApi";
import { platformPaysReturnLabel } from "./AftersaleDrawer";

const usd = (amount: string) => ({ amount, currency: "USD" });

const page = {
  items: [
    {
      aftersaleNo: "AS1",
      orderNo: "S1",
      type: "REFUND_ONLY_SHIPPED",
      status: "WAIT_SELLER_AUDIT",
      initiator: "BUYER",
      reasonCode: "DEFECTIVE",
      applyAmount: usd("30.00"),
      refundStatus: "FAILED",
      riskFlag: "DEST_MISMATCH",
      firstItemTitle: "Kettle",
      nodeDeadlineAt: "2026-11-02T10:00:00Z",
    },
  ],
  total: 1,
  page: 1,
  size: 20,
};

const detail = (over: Record<string, unknown> = {}) => ({
  summary: { ...page.items[0], policyIn: false, refundTotal: null },
  systemTrigger: null,
  responsibility: "SELLER",
  description: "loose part",
  items: [
    { itemId: "9", offerId: "1", title: "Kettle", itemType: "GOODS", quantity: "1", maxRefundable: usd("30.00"), applyAmount: usd("30.00") },
    { itemId: "10", offerId: "2", title: "Filter", itemType: "GIFT", quantity: "1", maxRefundable: usd("0.00"), applyAmount: usd("0.00") },
  ],
  gifts: [{ giftItemId: "10", title: "Filter", quantity: "1", deductValue: usd("12.00"), handling: "RETURN", result: "PENDING" }],
  refundFreight: usd("0.00"),
  sellerBorneFreight: usd("0.00"),
  returnLabelFee: usd("0.00"),
  giftDeduction: usd("0.00"),
  caseNo: "CS1",
  returnShipment: { method: "BUYER_SELF", carrierCode: "UPS", trackingNo: "1Z", signedAt: "2026-11-01T10:00:00Z" },
  timeline: [
    {
      actorType: "BUYER",
      action: "APPLY",
      content: "loose part",
      proposedAmount: usd("20.00"),
      evidenceUrls: ["https://s3.example.test/aftersale/2026/11/7-a.jpg?X-Amz-Signature=s"],
      at: "2026-11-01T10:00:00Z",
    },
  ],
  actions: ["APPROVE", "REJECT", "NEGOTIATE", "INSPECT", "RETRY_REFUND"],
  ...over,
});

const result = { aftersaleNo: "AS1", status: "REFUNDING", actions: [] };

describe("售后处理（异常队列）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("菜单：售后处理与验收权限其一可见；工具函数", () => {
    // 菜单分组后（变更 iteration-5 #802）客服在“零售运营”分组内
    const cs = (p: string) => filterMenu(MENU, new Set([p])).flatMap((g) => g.children ?? []).find((m) => m.key === "cs");
    expect(cs("aftersale:inspect")?.children?.map((c) => c.path)).toEqual(["/aftersales"]);
    expect(cs("aftersale:handle")?.children).toHaveLength(1);
    expect(fmt(null)).toBe("—");
    expect(fmt(usd("1.00"))).toBe("$1.00");
    // D8：买家责任、平台出了面单费、没从退款扣 → 免费退货政策
    const label = { labelFee: usd("6.77") };
    expect(platformPaysReturnLabel({ responsibility: "BUYER", returnLabelFee: usd("0.00"), returnShipment: label })).toBe(true);
    expect(platformPaysReturnLabel({ responsibility: "BUYER", returnLabelFee: usd("6.77"), returnShipment: label })).toBe(false);
    expect(platformPaysReturnLabel({ responsibility: "SELLER", returnLabelFee: usd("0.00"), returnShipment: label })).toBe(false);
    expect(platformPaysReturnLabel({ responsibility: "BUYER", returnLabelFee: null, returnShipment: null })).toBe(false);
  });

  it("第三方商家的售后单：商家列、筛选与代处理提示（变更 iteration-5 #1067）", async () => {
    const d = detail();
    serve(
      { path: "/api/admin/v1/aftersales/AS1", body: { ...d, summary: { ...d.summary, sellerId: "7" } } },
      { path: "/api/admin/v1/aftersales", body: { ...page, items: page.items.map((i) => ({ ...i, sellerId: "7" })) } },
      { path: "/api/admin/v1/merchant/seller-options", body: [{ sellerId: "7", name: "Mug House" }] },
    );
    renderPage(<AftersalePage />);
    expect((await screen.findAllByText("Mug House")).length).toBeGreaterThan(0);
    fireEvent.mouseDown(screen.getByLabelText("商家"));
    fireEvent.click(await screen.findByTitle("自营"));
    await waitFor(() => expect(calls.some((c) => c.path.includes("sellerId=1"))).toBe(true));
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    expect(await screen.findByText(/平台代为处理会在时间线上记为平台操作/)).toBeTruthy();
  });

  it("队列页签、搜索、详情；试算后同意（按行金额与追加运费）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/refund-preview", body: { aftersaleNo: "AS1", lines: [{ itemId: "9", maxByQuantity: usd("30.00"), lineBalance: usd("30.00"), violation: "EXCEEDS_LINE_BALANCE" }], freightBalance: usd("5.00"), refundTotal: usd("33.00"), valid: false } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/approve", body: result },
      { path: "/api/admin/v1/aftersales/AS1", body: detail() },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    expect(await screen.findByText("Kettle")).toBeTruthy();
    expect(screen.getAllByText("退款失败").length).toBeGreaterThan(1);
    // 原因、风控标记等内部枚举走字典显示（UAT §6.2 第 9 条）
    expect(screen.getByText("退货目的地不符")).toBeTruthy();
    expect(screen.getAllByText("质量问题 / 无法使用").length).toBeGreaterThan(0);
    expect(screen.queryByText("DEST_MISMATCH")).toBeNull();
    expect(screen.queryByText("DEFECTIVE")).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "待验收" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("queue=WAIT_INSPECT"))).toBe(true));
    fireEvent.change(screen.getByLabelText("售后单号或订单号"), { target: { value: "AS1" } });
    fireEvent.keyDown(screen.getByLabelText("售后单号或订单号"), { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.includes("keyword=AS1"))).toBe(true));

    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("loose part", { selector: "td *, td" })).toBeTruthy();
    expect(within(drawer).getByText("CS1")).toBeTruthy();
    expect(within(drawer).getByText(/买家 提交申请/)).toBeTruthy();
    expect(within(drawer).getAllByText("赠品").length).toBeGreaterThan(0);
    // 凭证为短时签名链接（迭代 4 #121），新标签页打开
    const evidence = within(drawer).getByRole("link", { name: "凭证 1" });
    expect(evidence.getAttribute("href")).toContain("X-Amz-Signature=");
    expect(evidence.getAttribute("rel")).toBe("noopener noreferrer");
    fireEvent.click(within(drawer).getByRole("button", { name: /同\s*意/ }));
    fireEvent.change(within(drawer).getByLabelText("同意金额 Kettle"), { target: { value: "31" } });
    fireEvent.change(within(drawer).getByLabelText("追加退运费"), { target: { value: "3" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /试\s*算/ }));
    expect(await within(drawer).findByText("试算超限")).toBeTruthy();
    expect(within(drawer).getByText(/EXCEEDS_LINE_BALANCE/)).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "确认同意" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/approve"))).toBe(true));
    const sent = calls.find((c) => c.path.endsWith("/approve"))!.body as Record<string, unknown>;
    expect(sent).toMatchObject({ approvedItems: [{ itemId: "9", amount: usd("31.00") }], refundFreight: usd("3.00") });
  });

  it("拒绝、协商、重试退款与验收（调低金额、赠品未退回）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/reject", body: { ...result, status: "REJECTED" } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/negotiate", body: result },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/retry-refund", status: 409, body: { code: "AFTERSALE_DISPUTE_HOLD", message: "This order is under a payment dispute." } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/inspect", body: result },
      { path: "/api/admin/v1/aftersales/AS1", body: detail() },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    await within(drawer).findByText("CS1");

    fireEvent.click(within(drawer).getByRole("button", { name: /拒\s*绝/ }));
    fireEvent.change(within(drawer).getByLabelText("拒绝理由"), { target: { value: "outside policy" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /提\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/reject"))).toBe(true));
    // 等拒绝完成（提示出现后才收起面板）：否则机器忙时“收起面板”落在下一步点开协商之后，协商面板被关掉
    await screen.findByText("已拒绝");

    fireEvent.click(await within(drawer).findByRole("button", { name: "留言 / 协商" }));
    fireEvent.change(within(drawer).getByLabelText("留言内容"), { target: { value: "checking" } });
    fireEvent.change(within(drawer).getByLabelText("提议金额"), { target: { value: "20" } });
    fireEvent.click(within(drawer).getByLabelText("仅内部可见"));
    fireEvent.click(within(drawer).getByRole("button", { name: /发\s*送/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/negotiate"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/negotiate"))!.body).toMatchObject({ message: "checking", internalNote: true, proposedAmount: usd("20.00") });

    fireEvent.click(within(drawer).getByRole("button", { name: "重试退款" }));
    expect(await screen.findByText("This order is under a payment dispute.")).toBeTruthy();

    fireEvent.click(within(drawer).getByRole("button", { name: /验\s*收/ }));
    await pick("验收结果", "有缺陷", drawer);
    fireEvent.change(within(drawer).getByLabelText("调低金额 Kettle"), { target: { value: "25" } });
    fireEvent.click(within(drawer).getByLabelText(/赠品已退回/));
    fireEvent.click(within(drawer).getByLabelText(/回补可售/));
    fireEvent.change(within(drawer).getByLabelText("验收说明"), { target: { value: "scratched" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "提交验收" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/inspect"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/inspect"))!.body).toMatchObject({
      result: "DEFECTIVE",
      remark: "scratched",
      restockItemIds: [],
      giftReturned: { "10": false },
      inspectedAmounts: { "9": usd("25.00") },
    });
  });

  it("安排返工：详情 actions 有 REDO_SERVICE 才显示；仓库看不到买家风险（变更 iteration-5 #322、#340）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "3", permissions: ["aftersale:inspect"] } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/redo-service", body: result },
      { path: "/api/admin/v1/aftersales/AS1", body: detail({ actions: ["REDO_SERVICE"] }) },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: "安排返工" }));
    expect(within(drawer).queryByLabelText("买家 ID")).toBeNull();
    fireEvent.change(within(drawer).getByLabelText("返工说明"), { target: { value: "Loose bracket" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /提\s*交|确\s*认/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/redo-service"));
      expect(c?.body).toMatchObject({ reason: "Loose bracket" });
    });
  });

  it("退货物流：显示面单问题与轨迹异常（变更 iteration-5 #711、#713）", async () => {
    serve(
      {
        path: "/api/admin/v1/aftersales/AS1",
        body: detail({
          actions: [],
          returnShipment: { method: "PREPAID_LABEL", carrierCode: null, trackingNo: null, labelIssue: "FAILED", trackException: "RETURN_TO_SENDER" },
        }),
      },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("面单问题")).toBeTruthy();
    expect(within(drawer).getByText("轨迹异常")).toBeTruthy();
    expect(within(drawer).getByText("退回发件人")).toBeTruthy();
    expect(within(drawer).getByText("生成失败，已转客服")).toBeTruthy();
    expect(within(drawer).getByText("预付面单")).toBeTruthy();
    expect(within(drawer).queryByText("RETURN_TO_SENDER")).toBeNull();
  });

  it("待验收但退货未签收：状态显示“退货在途（未签收）”（验收 2026-12-17，设计“售后”状态表）", async () => {
    serve(
      {
        path: "/api/admin/v1/aftersales/AS1",
        body: detail({
          summary: { ...page.items[0], status: "WAIT_SELLER_RECEIVE", policyIn: false, refundTotal: null },
          returnShipment: { method: "BUYER_SELF", carrierCode: "USPS", trackingNo: "9400", signedAt: null },
        }),
      },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("退货在途（未签收）")).toBeTruthy();
  });

  it("补发审核（须寄回）与买家退款风险解除", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/approve", body: result },
      { method: "POST", path: "/api/admin/v1/aftersales/buyers/77/refund-abuse", body: { buyerId: "77", level: "LOW", abuseListed: false, inrCount90d: 0, refundRate: "0" } },
      { path: "/api/admin/v1/aftersales/buyers/77/refund-risk", body: { buyerId: "77", level: "HIGH", abuseListed: true, inrCount90d: 2, refundRate: "0.6" } },
      { path: "/api/admin/v1/aftersales/AS1", body: detail({ summary: { ...page.items[0], type: "RESHIP" }, actions: ["APPROVE"] }) },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: /同\s*意/ }));
    fireEvent.click(within(drawer).getByLabelText("须寄回原件"));
    fireEvent.click(within(drawer).getByRole("button", { name: "确认同意" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/approve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/approve"))!.body).toMatchObject({ reshipWithReturn: true });

    fireEvent.change(within(drawer).getByLabelText("买家 ID"), { target: { value: "77" } });
    fireEvent.keyDown(within(drawer).getByLabelText("买家 ID"), { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await within(drawer).findByText("滥用名单")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "解除名单" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/refund-abuse"))).toBe(true));
  });

  const orderOf = (orderNo: string, itemId: string) => ({
    orderNo,
    status: "SHIPPED",
    lines: [{ itemId, title: `Kettle ${orderNo}`, saleAttrs: [], quantity: "2", payAmount: usd("40.00") }],
  });

  it("代客创建（强制退款）与缺货退款", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/on-behalf", body: { aftersaleNo: "AS7", status: "REFUNDING" } },
      { method: "POST", path: "/api/admin/v1/aftersales/seller-refunds", status: 422, body: { code: "AFTERSALE_NOT_ELIGIBLE", message: "This item isn't eligible for this request." } },
      { path: "/api/admin/v1/orders/S1", body: orderOf("S1", "9") },
      { path: "/api/admin/v1/orders/S2", body: orderOf("S2", "11") },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "代客创建" }));
    let dialog = await lastDialog();
    // 没加载商品不能提交；加载后按商品行填件数，不再手填 itemId（变更 iteration-5 #770）
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText("请先加载该子单的商品")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "加载商品" }));
    // 只有一行商品时缺省整行件数（后台验收 2026-12-18）
    expect(((await within(dialog).findByLabelText("本次件数 Kettle S1")) as HTMLInputElement).value).toBe("2");
    fireEvent.change(within(dialog).getByLabelText("本次件数 Kettle S1"), { target: { value: "1" } });
    // 规格为空时只显示商品名，不留多余的分隔符
    expect(within(dialog).getByText("Kettle S1")).toBeTruthy();
    fireEvent.click(within(dialog).getByLabelText("强制退款"));
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/on-behalf"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/on-behalf"))!.body).toMatchObject({
      orderNo: "S1",
      type: "REFUND_ONLY_SHIPPED",
      items: [{ itemId: "9", quantity: "1" }],
      reasonCode: "OTHER",
      force: true,
    });
    // 创建后切到“全部”并打开新单详情（后台验收 2026-12-18）
    await waitFor(() => expect(screen.getByRole("tab", { name: "全部" }).getAttribute("aria-selected")).toBe("true"));
    await waitFor(() => expect(calls.some((c) => c.method === "GET" && c.path.endsWith("/aftersales/AS7"))).toBe(true));

    fireEvent.click(await screen.findByRole("button", { name: "缺货退款" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "加载商品" }));
    fireEvent.change(await within(dialog).findByLabelText("本次件数 Kettle S2"), { target: { value: "1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText("This item isn't eligible for this request.")).toBeTruthy();
  });
  it("代客创建：未发货订单默认仅退款（未发货）与适用的原因（走查 FC-2，变更 5-#795）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/on-behalf", body: { aftersaleNo: "AS8", status: "REFUNDING" } },
      { path: "/api/admin/v1/orders/S3", body: { ...orderOf("S3", "12"), status: "WAIT_SHIP" } },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "代客创建" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S3" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "加载商品" }));
    fireEvent.change(await within(dialog).findByLabelText("本次件数 Kettle S3"), { target: { value: "1" } });
    expect(within(dialog).getByText("仅退款（未发货）")).toBeTruthy();
    expect(within(dialog).getByText("不想要了")).toBeTruthy();
    // 未发货时类型只剩“仅退款（未发货）”，原因只列适用的
    fireEvent.mouseDown(within(dialog).getByLabelText("原因"));
    expect(await screen.findByText("客服取消订单")).toBeTruthy();
    expect(screen.queryByText("运输破损")).toBeNull();
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/on-behalf"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/on-behalf"))!.body).toMatchObject({
      orderNo: "S3",
      type: "REFUND_ONLY_UNSHIPPED",
      reasonCode: "CHANGED_MIND",
    });
  });

  it("强制退款超过复核阈值：提交后提示待复核", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/on-behalf", body: { actions: [], reviewNo: "FR1", reviewStatus: "PENDING" } },
      { path: "/api/admin/v1/orders/S1", body: orderOf("S1", "9") },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "代客创建" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "加载商品" }));
    fireEvent.change(await within(dialog).findByLabelText("本次件数 Kettle S1"), { target: { value: "1" } });
    fireEvent.click(within(dialog).getByLabelText("强制退款"));
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText(/已提交复核 FR1/)).toBeTruthy();
    // 无 aftersale:force_refund 权限时不显示复核页签
    expect(screen.queryByRole("tab", { name: "强制退款复核" })).toBeNull();
  });

  it("强制退款复核：本人发起不可复核，他人通过与驳回", async () => {
    const review = (over: Record<string, unknown>) => ({
      reviewNo: "FR1",
      orderNo: "S1",
      type: "REFUND_ONLY_SHIPPED",
      items: [{ itemId: "9", quantity: "1" }],
      reasonCode: "OTHER",
      description: "ruling",
      caseNo: "CS9",
      amount: usd("620.00"),
      orderForcedTotal: usd("0.00"),
      threshold: usd("500.00"),
      status: "PENDING",
      requestedBy: "5",
      requestedAt: "2026-11-02T10:00:00Z",
      reviewable: true,
      ...over,
    });
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "6", permissions: ["aftersale:handle", "aftersale:force_refund"] } },
      { method: "POST", path: "/api/admin/v1/aftersales/force-refund-reviews/FR1/review", body: { aftersaleNo: "AS9", status: "REFUNDING", actions: [], reviewNo: "FR1", reviewStatus: "APPROVED" } },
      { method: "POST", path: "/api/admin/v1/aftersales/force-refund-reviews/FR3/review", status: 403, body: { code: "AFTERSALE_SELF_REVIEW", message: "You can't review a refund you requested." } },
      { path: "/api/admin/v1/aftersales/force-refund-reviews?status=REJECTED", body: [review({ reviewNo: "FR4", status: "REJECTED", reviewedBy: "6", reviewable: false })] },
      {
        path: "/api/admin/v1/aftersales/force-refund-reviews",
        body: [review({}), review({ reviewNo: "FR2", requestedBy: "6", reviewable: false }), review({ reviewNo: "FR3" })],
      },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("tab", { name: "强制退款复核" }));
    expect(await screen.findByText("FR1")).toBeTruthy();
    expect(screen.getByText("本人发起，须他人复核")).toBeTruthy();
    expect(screen.getAllByText("$0.00（阈值 $500.00）").length).toBe(3);

    fireEvent.click(screen.getAllByRole("button", { name: "通过并退款" })[0]);
    let dialog = await lastDialog();
    expect(within(dialog).getByText(/退款 \$620.00/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("复核意见"), { target: { value: "evidence ok" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认通过" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/FR1/review"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/FR1/review"))!.body).toEqual({ approved: true, remark: "evidence ok" });
    expect(await screen.findByText("已通过，售后单 AS9")).toBeTruthy();

    // 后端拒绝（如本人复核）时提示错误
    fireEvent.click(screen.getAllByRole("button", { name: /驳\s*回/ })[1]);
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: "确认驳回" }));
    expect(await screen.findByText("You can't review a refund you requested.")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/FR3/review"))!.body).toEqual({ approved: false });

    fireEvent.click(screen.getByText("已驳回"));
    expect(await screen.findByText("FR4")).toBeTruthy();
    expect(screen.getByText("复核人 6")).toBeTruthy();
  });
});

describe("售后时间线说明", () => {
  it("系统自动同意的英文说明按中文显示，规则码保留", async () => {
    const { timelineContent } = await import("./AftersaleDrawer");
    expect(timelineContent("Approved under return policy IN_WINDOW,POLICY_IN")).toBe("按退货政策自动同意（IN_WINDOW,POLICY_IN）");
    expect(timelineContent("买家说明")).toBe("买家说明");
  });
});
