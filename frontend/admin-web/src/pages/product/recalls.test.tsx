import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { RecallDetailPage } from "./RecallDetailPage";
import { RecallsPage } from "./RecallsPage";
import { invalidIds, splitIds } from "./recallApi";

const recall = {
  recallNo: "RC1",
  title: "Acme heater recall",
  productIds: ["2001"],
  offerIds: [],
  cpscRef: "26-123",
  hazard: "Fire hazard",
  remedy: "REFUND",
  noticeUrl: "https://www.cpsc.gov/x",
  noticeText: "Stop using it.",
  status: "OPEN",
  products: [{ productId: "2001", title: "Acme Heater" }],
  createdAt: "2026-11-03T01:00:00Z",
  version: 0,
};
const progress = {
  noticeStatus: "NOTIFYING",
  scanRound: 1,
  affectedOrders: 3,
  affectedLines: 4,
  notifiedOrders: 3,
  reachedBuyers: 2,
  closedUnpaidOrders: 1,
  eligibleLines: 2,
  autoRefundLines: 1,
  claimedLines: 1,
  completedLines: 1,
};

describe("召回单", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("id 列表按逗号、空格、换行分隔，忽略非数字", () => {
    expect(splitIds("1, 2\n3 x4，5")).toEqual(["1", "2", "3", "5"]);
    expect(splitIds(undefined)).toEqual([]);
    expect(invalidIds("2001, 20O2")).toEqual(["20O2"]);
    expect(invalidIds("2001\n2002")).toEqual([]);
  });

  it("列表与发起召回：提交产品 id 与公告字段", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/recalls",
        status: 201,
        body: { recallNo: "RC2" },
      },
      {
        path: "/api/admin/v1/recalls",
        body: { items: [recall], total: 1, page: 1, size: 20 },
      },
    );
    renderPage(<RecallsPage />, "/recalls", { "/recalls/:no": "召回详情页" });
    expect(await screen.findByText("Acme heater recall")).toBeTruthy();
    expect(screen.getByText("进行中")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /发起召回/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/产品 ID/), {
      target: { value: "2001, 2002" },
    });
    fireEvent.change(within(dialog).getByLabelText(/公告标题/), {
      target: { value: "Heater recall" },
    });
    fireEvent.change(within(dialog).getByLabelText(/危害说明/), {
      target: { value: "Fire" },
    });
    fireEvent.change(within(dialog).getByLabelText(/公告正文/), {
      target: { value: "Stop using it." },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: /发起召回/ }));
    expect(await screen.findByText("召回详情页")).toBeTruthy();
    const body = calls.find((c) => c.method === "POST")!.body as Record<string, unknown>;
    expect(body).toMatchObject({
      productIds: ["2001", "2002"],
      offerIds: [],
      title: "Heater recall",
      hazard: "Fire",
      remedy: "REFUND",
      noticeText: "Stop using it.",
    });
    expect(typeof body.requestId).toBe("string");
  });

  it("id 里有非法片段时不提交（召回不能撤销）", async () => {
    serve({ path: "/api/admin/v1/recalls", body: { items: [], total: 0, page: 1, size: 20 } });
    renderPage(<RecallsPage />, "/recalls");
    fireEvent.click(await screen.findByRole("button", { name: /发起召回/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText(/产品 ID/), { target: { value: "2001, 20O2" } });
    fireEvent.change(within(dialog).getByLabelText(/公告标题/), { target: { value: "Heater recall" } });
    fireEvent.change(within(dialog).getByLabelText(/危害说明/), { target: { value: "Fire" } });
    fireEvent.change(within(dialog).getByLabelText(/公告正文/), { target: { value: "Stop using it." } });
    fireEvent.click(within(dialog).getByRole("button", { name: /发起召回/ }));
    expect(await screen.findByText(/不是有效的 id：20O2/)).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
  });

  it("详情看板：触达数、申请数、完成数；立即推进与结束召回", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/recalls/RC1/advance",
        body: { recall, progress: { ...progress, reachedBuyers: 5 } },
      },
      {
        method: "POST",
        path: "/api/admin/v1/recalls/RC1/close",
        body: { ...recall, status: "CLOSED", version: 1 },
      },
      { path: "/api/admin/v1/recalls/RC1", body: { recall, progress } },
    );
    const client = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    render(
      <QueryClientProvider client={client}>
        <AntApp>
          <MemoryRouter initialEntries={["/recalls/RC1"]}>
            <Routes>
              <Route path="/recalls/:recallNo" element={<RecallDetailPage />} />
            </Routes>
          </MemoryRouter>
        </AntApp>
      </QueryClientProvider>,
    );
    expect(await screen.findByText("Acme heater recall")).toBeTruthy();
    expect(screen.getByText("触达数（买家）")).toBeTruthy();
    expect(screen.getByText("申请数")).toBeTruthy();
    expect(screen.getByText("完成数")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /立即推进触达/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/advance"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /结束召回/ }));
    const confirms = await screen.findAllByRole("button", {
      name: /确\s*定|OK/,
    });
    fireEvent.click(confirms[confirms.length - 1]);
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/close"))?.body).toEqual({
        version: 0,
      }),
    );
  });
});
