import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { PickupDeskPage } from "./PickupDeskPage";
import { printLabels } from "./pickupApi";

const base = "/api/admin/v1/fulfillment/pickups";
const order = {
  deliveryNo: "D1",
  orderNo: "S1",
  storeId: "9",
  storeName: "余杭店",
  status: "PENDING_PICKUP_PREP",
  packageCount: 1,
  items: [{ itemId: "11", title: "保温杯", quantity: "2" }],
  payAmount: "50.00",
  currency: "CNY",
  contactName: "李四",
  phoneMasked: "138****5011",
};
const label = { deliveryNo: "D1", pickupNo: "A-001", packageCount: 2, holdUntil: "2027-01-05T13:00:00Z", scanUrl: "https://x.test/pickup/tok" };
const list = (o: object) => ({ path: base, body: { items: [o], total: 1, page: 1, size: 20 } });
const stores = { path: `${base}/stores`, body: [{ id: "9", name: "余杭店" }] };

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("门店自提（cn-#144）", () => {
  it("备好后填件数，弹出带取货号和二维码的标签", async () => {
    serve(stores, list(order), { method: "POST", path: `${base}/D1/ready`, body: label });
    renderPage(<PickupDeskPage />);
    fireEvent.click(await screen.findByRole("button", { name: "已备好" }));
    fireEvent.change(screen.getByLabelText("包裹件数"), { target: { value: "2" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s?定/ }));
    expect(await screen.findByText("A-001")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/ready"))?.body).toEqual({ packageCount: 2 });
    expect(screen.getByText("共 2 件，每件贴一张")).toBeTruthy();
  });

  it("无法备货须填原因，带上不能再卖的商品", async () => {
    serve(stores, list(order), { method: "POST", path: `${base}/D1/unavailable`, status: 204 });
    renderPage(<PickupDeskPage />);
    fireEvent.click(await screen.findByRole("button", { name: "无法备货" }));
    const ok = screen.getByRole("button", { name: "整单退款" }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.click(screen.getByRole("checkbox", { name: "保温杯" }));
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "外壳破损" } });
    fireEvent.click(ok);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/unavailable"))?.body).toEqual({ unsellableItemIds: ["11"], reason: "外壳破损" }),
    );
  });

  it("取货码加手机后 4 位查单后交货；扫二维码不要手机号；不能交货时给出原因", async () => {
    const ready = { ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001" };
    serve(stores, list(ready), { method: "POST", path: `${base}/lookup`, body: ready }, { method: "POST", path: `${base}/D1/hand-over`, status: 204 });
    renderPage(<PickupDeskPage />);
    fireEvent.change(await screen.findByLabelText("取货码"), { target: { value: "1234 5678" } });
    const find = screen.getByRole("button", { name: /查\s?单/ }) as HTMLButtonElement;
    expect(find.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("手机后 4 位"), { target: { value: "5011" } });
    fireEvent.click(find);
    fireEvent.click(await screen.findByRole("button", { name: "确认交货" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/hand-over"))?.body).toEqual({ storeId: "9", dueCollected: false }));
    expect(calls.find((c) => c.path.endsWith("/lookup"))?.body).toEqual({ storeId: "9", code: "12345678", phoneLast4: "5011" });

    serve(stores, list(ready), { method: "POST", path: `${base}/lookup`, body: { ...ready, block: "WRONG_STORE" } });
    fireEvent.change(screen.getByLabelText("取货码"), { target: { value: "abc.def" } });
    expect(screen.queryByLabelText("手机后 4 位")).toBeNull();
    fireEvent.click(find);
    expect(await screen.findByText("不是本门店的自提单")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "确认交货" })).toBeNull();
  });

  it("有差价的单：勾选已收差价后才能交货", async () => {
    serve(
      stores,
      list(order),
      { method: "POST", path: `${base}/lookup`, body: { ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001", dueAmount: "3.20", overdue: true } },
      { method: "POST", path: `${base}/D1/hand-over`, status: 204 },
    );
    renderPage(<PickupDeskPage />);
    fireEvent.change(await screen.findByRole("textbox", { name: "取货码" }), { target: { value: "12345678" } });
    fireEvent.change(screen.getByRole("textbox", { name: "手机后 4 位" }), { target: { value: "8000" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s?单/ }));
    const confirm = (await screen.findByRole("button", { name: "确认交货" })) as HTMLButtonElement;
    expect(screen.getByText("已过最晚取货时间，交货前请检查品质")).toBeTruthy();
    expect(confirm.disabled).toBe(true);
    fireEvent.click(screen.getByRole("checkbox", { name: "已用店内收款码收差价 3.20 元" }));
    fireEvent.click(confirm);
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/hand-over"))?.body).toMatchObject({ dueCollected: true }));
  });

  it("已交货的单可以退差价；失败后再点用同一个幂等键", async () => {
    const path = `${base}/orders/${order.orderNo}/refund-difference`;
    serve(stores, list({ ...order, status: "DELIVERED", handedOverAt: "2026-12-29T06:00:00Z" }), { method: "POST", path, status: 502 });
    renderPage(<PickupDeskPage />);
    fireEvent.click(await screen.findByRole("button", { name: "退差价" }));
    fireEvent.change(await screen.findByLabelText("退款金额（元）"), { target: { value: "3.2" } });
    const ok = screen.getByRole("button", { name: /确\s?定/ });
    fireEvent.click(ok);
    await waitFor(() => expect(calls.filter((c) => c.path === path)).toHaveLength(1));
    await waitFor(() => expect(ok.className).not.toContain("loading"));
    fireEvent.click(ok);
    await waitFor(() => expect(calls.filter((c) => c.path === path)).toHaveLength(2));
    const sent = calls.filter((c) => c.path === path);
    expect(sent[0]?.body).toMatchObject({ itemId: "11", amount: "3.2" });
    expect(sent[0]?.key).toBeTruthy();
    expect(sent[1]?.key).toBe(sent[0]?.key);
  });

  it("逾期未取的单提示电话催领，不提供退款确认，仍可延长", async () => {
    serve(stores, list({ ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001", toConfirm: true, overdue: true }));
    renderPage(<PickupDeskPage />);
    expect(await screen.findByText("逾期未取，请电话催领")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "包裹还在，退款" })).toBeNull();
    expect(screen.getByRole("button", { name: /延\s?长/ })).toBeTruthy();
  });

  it("逾期未取结案：须填原因；结案后没有退差价", async () => {
    serve(stores, list({ ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001", overdue: true }), { method: "POST", path: `${base}/D1/close-uncollected`, status: 204 });
    const view = renderPage(<PickupDeskPage />);
    fireEvent.click(await screen.findByRole("button", { name: "逾期未取结案" }));
    const ok = screen.getByRole("button", { name: /确\s?定/ }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "电话三次未接" } });
    fireEvent.click(ok);
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/close-uncollected"))?.body).toEqual({ reason: "电话三次未接" }));
    view.unmount();

    serve(stores, list({ ...order, status: "DELIVERED", pickupNo: "A-001", handedOverAt: "2026-12-31T06:00:00Z", handedMethod: "UNCOLLECTED" }));
    renderPage(<PickupDeskPage />);
    expect(await screen.findByText("A-001")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "退差价" })).toBeNull();
    expect(screen.getAllByText("逾期未取结案").length).toBeGreaterThan(0);
    expect(screen.queryByText("已签收")).toBeNull();
  });

  it("没过期或买家已申请取消的单不能结案", async () => {
    serve(stores, list({ ...order, status: "READY_FOR_PICKUP", overdue: true, cancelRequestedAt: "2026-12-29T06:00:00Z" }));
    renderPage(<PickupDeskPage />);
    expect(await screen.findByText("买家申请取消")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "逾期未取结案" })).toBeNull();
  });

  it("查看电话：点开才取完整号码；已交货的单没有入口", async () => {
    serve(stores, list({ ...order, status: "READY_FOR_PICKUP", overdue: true }), { method: "POST", path: `${base}/D1/contact/reveal`, body: { name: "李四", phone: "13800975011" } });
    const view = renderPage(<PickupDeskPage />);
    const open = await screen.findByRole("button", { name: "查看电话" });
    expect(screen.queryByText("13800975011")).toBeNull();
    fireEvent.click(open);
    expect(await screen.findByText("13800975011")).toBeTruthy();
    view.unmount();

    serve(stores, list({ ...order, status: "DELIVERED", handedOverAt: "2026-12-29T06:00:00Z" }));
    renderPage(<PickupDeskPage />);
    await screen.findByRole("button", { name: "退差价" });
    expect(screen.queryByRole("button", { name: "查看电话" })).toBeNull();
  });

  it("买家申请取消的单：只能确认包裹还在或补记交货", async () => {
    serve(stores, list({ ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001", toConfirm: true, cancelRequestedAt: "2027-01-01T00:00:00Z" }), {
      method: "POST",
      path: `${base}/D1/confirm-expired`,
      status: 204,
    });
    renderPage(<PickupDeskPage />, "/?tab=TO_CONFIRM");
    expect(await screen.findByText("买家申请取消")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /延\s?长/ })).toBeNull();
    expect(screen.queryByRole("button", { name: "无法备货" })).toBeNull();
    expect(screen.getByRole("button", { name: "补记交货" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "包裹还在，退款" }));
    const dialog = await lastDialog();
    expect(dialog.textContent).toContain("这次取消就不退款");
    expect(calls.some((c) => c.path.endsWith("/confirm-expired"))).toBe(false);
    fireEvent.click(within(dialog).getByRole("button", { name: "包裹还在，退款" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/confirm-expired"))).toBe(true));
  });

  it("待取货的单可以延长、补记交货、补打标签；操作失败时给出提示且不关窗", async () => {
    const ready = { ...order, status: "READY_FOR_PICKUP", pickupNo: "A-001" };
    serve(
      stores,
      list(ready),
      { method: "POST", path: `${base}/D1/extend`, body: { holdUntil: "2027-01-08T13:00:00Z" } },
      { method: "POST", path: `${base}/D1/record`, status: 409, body: { code: "FUL_PICKUP_NOT_ALLOWED", message: "正在退款" } },
      { method: "POST", path: `${base}/D1/label`, body: label },
    );
    renderPage(<PickupDeskPage />, "/?tab=READY");
    fireEvent.click(await screen.findByRole("button", { name: /延\s?长/ }));
    fireEvent.change(screen.getByLabelText("延长几个营业日"), { target: { value: "3" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s?定/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/extend"))?.body).toEqual({ days: 3 }));
    await waitFor(() => expect(screen.queryByLabelText("延长几个营业日")).toBeNull());

    fireEvent.click(screen.getByRole("button", { name: "补记交货" }));
    fireEvent.change(screen.getByLabelText("原因"), { target: { value: "买家已取走" } });
    fireEvent.click(screen.getByRole("button", { name: /确\s?定/ }));
    expect(await screen.findByText(/正在退款/)).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/record"))?.body).toEqual({ reason: "买家已取走" });
    expect(screen.getByLabelText("原因")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "补打标签" }));
    expect(await screen.findByText("共 2 件，每件贴一张")).toBeTruthy();
  });

  it("已交货页签显示交货方式；按订单号搜索；退款中的单没有操作", async () => {
    const done = { ...order, status: "DELIVERED", handedOverAt: "2027-01-02T03:00:00Z", handedMethod: "STAFF_RECORDED", handedNote: "货已取走" };
    serve(stores, list(done));
    renderPage(<PickupDeskPage />, "/?tab=DONE");
    expect(await screen.findByText("店员补记：货已取走")).toBeTruthy();
    const search = screen.getByLabelText("订单号或取货号");
    fireEvent.change(search, { target: { value: " S1 " } });
    fireEvent.keyDown(search, { key: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.includes("keyword=S1"))).toBe(true));

    serve(stores, list({ ...order, refundReason: "UNAVAILABLE" }));
    fireEvent.click(screen.getByRole("tab", { name: "全部" }));
    expect(await screen.findByText("退款中或已退款")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "已备好" })).toBeNull();
  });

  it("备货超时标出来；没有门店时提示先去设置", async () => {
    serve(stores, list({ ...order, expectedReadyAt: "2020-01-01T00:00:00Z" }));
    renderPage(<PickupDeskPage />);
    expect(await screen.findByText("已超时")).toBeTruthy();
    cleanup();
    serve({ path: `${base}/stores`, body: [] });
    renderPage(<PickupDeskPage />);
    expect(await screen.findByText(/还没有门店开通自提/)).toBeTruthy();
  });

  it("标签每件打印一张，不含买家信息", () => {
    printLabels({ ...label, selfService: false }, "余杭店", "<svg></svg>");
    const frame = document.querySelector("iframe") as HTMLIFrameElement;
    const pages = Array.from(frame.contentDocument!.querySelectorAll("section")).map((x) => x.textContent);
    expect(pages).toEqual(["余杭店A-0011 / 2", "余杭店A-0012 / 2"]);
    expect(frame.contentDocument!.querySelectorAll("svg")).toHaveLength(2);
    expect(frame.contentDocument!.querySelector("style")?.textContent).toContain("size:76mm 130mm");
    frame.remove();
  });

  it("能自助取件的标签写明用微信扫（cn-#151）", () => {
    printLabels({ ...label, selfService: true }, "余杭店", "<svg></svg>");
    const frame = document.querySelector("iframe") as HTMLIFrameElement;
    expect(frame.contentDocument!.querySelector("section")?.textContent).toBe("余杭店A-0011 / 2请用微信扫一扫，自助取件");
    frame.remove();
  });
});
