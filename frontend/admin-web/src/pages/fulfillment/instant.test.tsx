import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { InstantDeskPage } from "./InstantDeskPage";

const base = "/api/admin/v1/fulfillment/instant";
const order = {
  deliveryNo: "D1",
  orderNo: "S1",
  storeId: "9",
  storeName: "余杭店",
  status: "PENDING_INSTANT_PREP",
  packageCount: 1,
  distanceMeters: 1830,
  items: [{ itemId: "11", title: "保温杯", quantity: "2" }],
  contactName: "李四",
  phoneMasked: "138****5011",
  cost: "0.00",
  currency: "CNY",
};
const waiting = { ...order, status: "READY_FOR_RIDER", riderStatus: "PENDING", riderCalledAt: "2027-01-05T03:00:00Z" };
const list = (o: object) => ({ path: base, body: { items: [o], total: 1, page: 1, size: 20 } });
const stores = { path: `${base}/stores`, body: [{ id: "9", name: "余杭店" }] };
const done = (action: string) => ({ method: "POST", path: `${base}/D1/${action}`, status: 204 });
const sent = (action: string) => calls.find((c) => c.path === `${base}/D1/${action}`);
const button = (name: string | RegExp) => screen.findByRole("button", { name });
const reason = (v: string) => fireEvent.change(screen.getByLabelText("原因"), { target: { value: v } });

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("即时配送（cn-#170）", () => {
  it("备好后填件数，随即叫骑手", async () => {
    serve(stores, list(order), done("ready"));
    renderPage(<InstantDeskPage />);
    fireEvent.click(await button("已备好"));
    expect(screen.getByText("1.8 公里")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("包裹件数"), { target: { value: "2" } });
    fireEvent.click(await button(/确\s?定/));
    await waitFor(() => expect(sent("ready")?.body).toEqual({ packageCount: 2 }));
  });

  it("没人接单：写明原因和办法，可以重叫；骑手还在等时不能直接记已送到", async () => {
    serve(stores, list({ ...waiting, attention: "NO_RIDER", attentionReason: "NO_COURIER" }), done("redial"));
    renderPage(<InstantDeskPage />, "/?tab=ATTENTION");
    expect(await screen.findByText("一直没人接单：附近没有可用骑手")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "记已送到" })).toBeNull();
    fireEvent.click(await button("重叫骑手"));
    expect(await screen.findByText(/会先撤回现在的骑手/)).toBeTruthy();
    fireEvent.click(await button(/重\s?叫$/));
    await waitFor(() => expect(sent("redial")).toBeTruthy());
  });

  it("门店想自己送：先停止叫骑手", async () => {
    serve(stores, list(waiting), done("stop-rider"));
    renderPage(<InstantDeskPage />, "/?tab=WAITING");
    fireEvent.click(await button("不叫骑手了"));
    fireEvent.click(await button("不叫了"));
    await waitFor(() => expect(sent("stop-rider")).toBeTruthy());
  });

  it("结果不明时只能先核实，原因必填", async () => {
    serve(stores, list({ ...waiting, riderStatus: "UNKNOWN", attention: "CALL_UNKNOWN" }), done("confirm-no-rider"));
    renderPage(<InstantDeskPage />, "/?tab=WAITING");
    fireEvent.click(await button("核实没有骑手"));
    expect(screen.queryByRole("button", { name: "重叫骑手" })).toBeNull();
    const ok = (await button(/确\s?定/)) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    reason("客服说没有这一单");
    fireEvent.click(ok);
    await waitFor(() => expect(sent("confirm-no-rider")?.body).toEqual({ reason: "客服说没有这一单" }));
  });

  it("没叫成：可以记已送到，也可以整单退款并勾选不能再卖的商品", async () => {
    serve(stores, list({ ...waiting, riderStatus: "FAILED", attention: "CALL_FAILED" }), done("record-delivered"), done("undeliverable"));
    renderPage(<InstantDeskPage />, "/?tab=WAITING");
    fireEvent.click(await button("记已送到"));
    reason("店员送到");
    fireEvent.click(await button(/确\s?定/));
    await waitFor(() => expect(sent("record-delivered")?.body).toEqual({ reason: "店员送到" }));
    await waitFor(() => expect(screen.queryByLabelText("原因")).toBeNull());
    fireEvent.click(await button("整单退款"));
    fireEvent.click(screen.getByRole("checkbox", { name: "保温杯" }));
    reason("摔坏了");
    const all = screen.getAllByRole("button", { name: "整单退款" });
    fireEvent.click(all[all.length - 1]);
    await waitFor(() => expect(sent("undeliverable")?.body).toEqual({ unsellableItemIds: ["11"], reason: "摔坏了" }));
  });

  it("点开才取收货人电话地址和骑手电话", async () => {
    serve(
      stores,
      list({ ...waiting, status: "SHIPPED", riderStatus: "DELIVERING", cost: "12.50" }),
      { method: "POST", path: `${base}/D1/contact/reveal`, body: { name: "李四", phone: "13800975011", address: "文一西路 1 号" } },
      { method: "POST", path: `${base}/D1/rider/reveal`, body: { found: true, name: "王骑手", phone: "13900000000" } },
    );
    renderPage(<InstantDeskPage />, "/?tab=DELIVERING");
    expect(await screen.findByText("12.50 CNY")).toBeTruthy();
    fireEvent.click(await button("电话和地址"));
    expect(await screen.findByText("文一西路 1 号")).toBeTruthy();
    fireEvent.click(await button("骑手电话"));
    expect(await screen.findByText("13900000000")).toBeTruthy();
  });

  it("买家取消在等撤回、门店已要求退款时不能再操作", async () => {
    serve(stores, list({ ...waiting, cancelling: true }));
    renderPage(<InstantDeskPage />, "/?tab=WAITING");
    expect(await screen.findByText("买家已取消，正在撤回骑手")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "重叫骑手" })).toBeNull();
  });
});
