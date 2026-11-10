import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import AccountRecallsPage from "@/app/account/recalls/page";
import RecallNoticePage from "@/app/recalls/[recallNo]/page";
import RecallsPage from "@/app/recalls/page";
import { lineStatusText } from "@/lib/recall";
import { MyRecallItems, RecallList, RecallNoticeView } from "./recall-views";

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }) }));

/** 召回公告与领取补救（迭代 5 切片 5C，变更 iteration-5 #72）。 */
type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: {
  method: string;
  path: string;
  body?: Record<string, unknown>;
}[] = [];

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({
        method,
        path,
        body: init?.body ? JSON.parse(String(init.body)) : undefined,
      });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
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
  routes = [];
});

const notice = {
  recallNo: "RC1",
  title: "Acme heater recall",
  hazard: "The heater can overheat, posing a fire hazard.",
  remedy: "REFUND",
  cpscRef: "26-123",
  noticeUrl: "https://www.cpsc.gov/x",
  noticeText: "Stop using the heater now.",
  status: "OPEN",
  products: [{ productId: "2001", title: "Acme Heater 1500W" }],
  openedAt: "2026-11-03T01:00:00Z",
};
const eligible = {
  recallNo: "RC1",
  recallTitle: "Acme heater recall",
  orderNo: "O1",
  itemId: "11",
  itemTitle: "Acme Heater 1500W",
  remedy: "REFUND",
  status: "ELIGIBLE",
  claimable: true,
};
const auto = {
  ...eligible,
  itemId: "12",
  orderNo: "O2",
  status: "AUTO_REFUND",
  claimable: false,
  aftersaleNo: "AS1",
};

describe("召回公告", () => {
  it("列表：进行中的召回与补救方式；无召回时提示", async () => {
    routes = [
      {
        path: "/api/buyer/v1/recalls",
        body: [notice, { ...notice, recallNo: "RC0", title: "Old recall", status: "CLOSED" }],
      },
    ];
    render(<RecallList />);
    expect(await screen.findByRole("link", { name: "Acme heater recall" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Acme heater recall" }).getAttribute("href")).toBe("/recalls/RC1");
    expect(screen.getByText(/Closed ·/)).toBeTruthy();
    cleanup();
    routes = [{ path: "/api/buyer/v1/recalls", body: [] }];
    render(<RecallList />);
    expect(await screen.findByTestId("recalls-empty")).toBeTruthy();
  });

  it("游客：公告与危害可见，提示登录查看自己的商品", async () => {
    routes = [
      {
        path: "/api/buyer/v1/auth/session",
        status: 401,
        body: { code: "COMMON_UNAUTHENTICATED", message: "Sign in" },
      },
      { path: "/api/buyer/v1/recalls/RC1", body: notice },
    ];
    render(<RecallNoticeView recallNo="RC1" />);
    expect(
      await screen.findByRole("heading", {
        level: 1,
        name: "Acme heater recall",
      }),
    ).toBeTruthy();
    expect(screen.getByText(/fire hazard/)).toBeTruthy();
    expect(screen.getByText(/CPSC recall number 26-123/)).toBeTruthy();
    expect(await screen.findByRole("link", { name: "Sign in" })).toBeTruthy();
    expect(calls.some((c) => c.path.startsWith("/api/buyer/v1/account/recalls"))).toBe(false);
  });

  it("登录买家：只对可领取的行显示按钮，领取后刷新；未发货的行说明已自动退款", async () => {
    routes = [
      {
        path: "/api/buyer/v1/auth/session",
        body: { userId: "7", displayName: "Ann" },
      },
      {
        method: "POST",
        path: "/api/buyer/v1/account/recalls/claims",
        body: {
          ...eligible,
          status: "CLAIMED",
          claimable: false,
          aftersaleNo: "AS2",
        },
      },
      { path: "/api/buyer/v1/account/recalls", body: [eligible, auto] },
      { path: "/api/buyer/v1/recalls/RC1", body: notice },
    ];
    render(<RecallNoticeView recallNo="RC1" />);
    const button = await screen.findByRole("button", { name: "Get a refund" });
    expect(screen.getAllByRole("button")).toHaveLength(1);
    expect(screen.getByText(/canceled it and are refunding you automatically/)).toBeTruthy();
    fireEvent.click(button);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST")?.body).toEqual({
        recallNo: "RC1",
        itemId: "11",
        choice: "REFUND",
      }),
    );
    expect(calls.filter((c) => c.path.startsWith("/api/buyer/v1/account/recalls?recallNo=RC1")).length).toBeGreaterThanOrEqual(2);
  });

  it("不存在的召回给出提示", async () => {
    routes = [
      {
        path: "/api/buyer/v1/auth/session",
        status: 401,
        body: { code: "COMMON_UNAUTHENTICATED", message: "x" },
      },
    ];
    render(<RecallNoticeView recallNo="RCX" />);
    expect(await screen.findByText("We couldn't find this recall.")).toBeTruthy();
  });

  it("行状态说明只看后端状态", () => {
    expect(
      lineStatusText({
        ...eligible,
        status: "CLAIMED",
        claimable: false,
        caseNo: "CS9",
      }, testT("lib.recall")),
    ).toContain("CS9");
    expect(lineStatusText({ ...eligible, status: "SKIPPED", claimable: false }, testT("lib.recall"))).toContain("already refunded");
    expect(lineStatusText(eligible as never, testT("lib.recall"))).toContain("request your remedy");
  });

  it("路由页面：列表、公告（读取路由参数）与我的召回商品", async () => {
    routes = [
      { path: "/api/buyer/v1/auth/session", body: { userId: "7", displayName: "Ann" } },
      {
        path: "/api/buyer/v1/account/recalls",
        body: [{ ...eligible, status: "CLAIMED", claimable: false, caseNo: "CS9", remedy: "REPAIR" }],
      },
      {
        path: "/api/buyer/v1/recalls/RC1",
        body: { ...notice, status: "CLOSED", noticeUrl: undefined, cpscRef: undefined, products: [] },
      },
      { path: "/api/buyer/v1/recalls", body: [notice] },
    ];
    render(<RecallsPage />);
    expect(await screen.findByRole("heading", { level: 1, name: "Product safety recalls" })).toBeTruthy();
    cleanup();
    render(await RecallNoticePage({ params: Promise.resolve({ recallNo: "RC1" }) }));
    expect(await screen.findByText("Recall closed")).toBeTruthy();
    expect(screen.queryByText("Read the official recall notice")).toBeNull();
    cleanup();
    render(<AccountRecallsPage />);
    expect(await screen.findByRole("heading", { level: 1, name: "Recalled items" })).toBeTruthy();
    // 全部召回：带召回标题链接；已领取的维修显示客服工单
    expect(await screen.findByRole("link", { name: "Acme heater recall" })).toBeTruthy();
    expect(screen.getByText(/Support request CS9/)).toBeTruthy();
  });

  it("没有受影响的商品、领取失败与加载失败", async () => {
    routes = [
      { path: "/api/buyer/v1/auth/session", body: { userId: "7", displayName: "Ann" } },
      {
        method: "POST",
        path: "/api/buyer/v1/account/recalls/claims",
        status: 422,
        body: { code: "AFTERSALE_NOT_ELIGIBLE", message: "Not eligible" },
      },
      { path: "/api/buyer/v1/account/recalls", body: [] },
    ];
    render(<MyRecallItems recallNo="RC1" />);
    expect(await screen.findByTestId("recall-mine-empty")).toBeTruthy();
    cleanup();
    routes = [
      { path: "/api/buyer/v1/auth/session", body: { userId: "7", displayName: "Ann" } },
      {
        method: "POST",
        path: "/api/buyer/v1/account/recalls/claims",
        status: 422,
        body: { code: "AFTERSALE_NOT_ELIGIBLE", message: "Not eligible" },
      },
      {
        path: "/api/buyer/v1/account/recalls",
        body: [
          { ...eligible, remedy: "REPLACE" },
          { ...auto, claimable: false },
        ],
      },
    ];
    render(<MyRecallItems />);
    fireEvent.click(await screen.findByRole("button", { name: "Request a replacement" }));
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Track your request" }).getAttribute("href")).toBe("/returns/AS1");
    cleanup();
    routes = [{ path: "/api/buyer/v1/recalls", status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } }];
    render(<RecallList />);
    fireEvent.click(await screen.findByRole("button", { name: "Try again" }));
    await waitFor(() => expect(calls.filter((c) => c.path.startsWith("/api/buyer/v1/recalls")).length).toBe(2));
  });
});
