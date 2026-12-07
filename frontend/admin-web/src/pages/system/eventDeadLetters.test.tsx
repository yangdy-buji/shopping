import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { JobsPage } from "./JobsPage";

const okButton = async () => {
  const buttons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
  return buttons[buttons.length - 1];
};

const LIST = "/api/admin/v1/ops/event-dead-letters";

describe("定时任务 / 事件死信（变更 iteration-5 #822）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出被放弃的事件；待处理的可重投（二次确认），已重投的没有按钮", async () => {
    serve(
      { method: "POST", path: `${LIST}/e-1/requeue`, body: { id: "e-1" } },
      {
        path: LIST,
        body: {
          total: 2,
          items: [
            {
              id: "e-1",
              listenerId: "com.yuanyuan.settlement.application.OrderPaidListener.on(com.yuanyuan.events.trade.OrderPaid)",
              eventType: "com.yuanyuan.events.trade.OrderPaid",
              publishedAt: "2026-12-05T08:00:00Z",
              deadAt: "2026-12-06T10:00:00Z",
              attempts: 30,
              requeuedCount: 0,
            },
            {
              id: "e-2",
              listenerId: "com.yuanyuan.search.application.IndexListener.on(com.yuanyuan.events.product.OfferChanged)",
              eventType: "com.yuanyuan.events.product.OfferChanged",
              publishedAt: "2026-12-04T08:00:00Z",
              deadAt: "2026-12-05T10:00:00Z",
              attempts: 30,
              requeuedCount: 1,
              requeuedAt: "2026-12-06T11:00:00Z",
            },
          ],
        },
      },
      { path: "/api/admin/v1/system/jobs", body: [] },
    );
    renderPage(<JobsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "事件死信" }));

    // 监听器与事件类型只显示末两段，完整名在悬浮提示
    expect(await screen.findByText("OrderPaidListener.on")).toBeTruthy();
    expect(screen.getByText("trade.OrderPaid")).toBeTruthy();
    expect(screen.getByTitle("com.yuanyuan.events.trade.OrderPaid")).toBeTruthy();
    expect(screen.getByText("待处理")).toBeTruthy();
    expect(screen.getByText("已重投")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "重投 e-2" })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "重投 e-1" }));
    // antd 的确认框在 jsdom 里标题出现两处
    expect((await screen.findAllByText("重投这条事件？")).length).toBeGreaterThan(0);
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.click(await okButton());
    await waitFor(() => {
      const post = calls.find((c) => c.method === "POST");
      expect(post?.path).toBe(`${LIST}/e-1/requeue`);
    });
    expect(calls.filter((c) => c.method === "POST")).toHaveLength(1);
    // 重投后重新拉列表
    await waitFor(() => expect(calls.filter((c) => c.method === "GET" && c.path.startsWith(LIST)).length).toBeGreaterThanOrEqual(2));
  });

  it("没有死信时显示说明文字", async () => {
    serve({ path: LIST, body: { total: 0, items: [] } }, { path: "/api/admin/v1/system/jobs", body: [] });
    renderPage(<JobsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "事件死信" }));
    expect(await screen.findByText("没有被放弃的事件。事件补投失败到上限后才会出现在这里。")).toBeTruthy();
  });
});
