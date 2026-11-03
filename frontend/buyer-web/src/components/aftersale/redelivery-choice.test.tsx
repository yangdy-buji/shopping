import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { RedeliveryChoice } from "./redelivery-choice";
import { ReturnDetailView } from "./returns-views";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }) }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined;
      calls.push({ method, path, body });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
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
});

const addresses = [
  { id: "11", isDefault: false, address: { receiverName: "Ann", line1: "1 Old St", city: "Austin", region: "TX", postalCode: "78701" } },
  { id: "12", isDefault: true, address: { receiverName: "Ann", line1: "9 New St", city: "Austin", region: "TX", postalCode: "78702" } },
];

describe("RedeliveryChoice（退回发件人改地址重发，变更 iteration-4 #382）", () => {
  it("默认选中默认地址，重发提交 addressId；退款不带地址；失败显示后端提示", async () => {
    routes = [
      { path: "/api/buyer/v1/addresses", body: addresses },
      { method: "POST", path: "/api/buyer/v1/aftersales/AS9/redelivery", body: { aftersaleNo: "AS9", status: "RESHIPPING" } },
    ];
    const done = vi.fn();
    render(<RedeliveryChoice aftersaleNo="AS9" deadline="2026-11-10T00:00:00Z" onDone={done} />);
    const select = (await screen.findByLabelText("Ship to")) as HTMLSelectElement;
    expect(select.value).toBe("12");
    fireEvent.change(select, { target: { value: "11" } });
    fireEvent.click(screen.getByRole("button", { name: "Ship it again for free" }));
    await waitFor(() => expect(done).toHaveBeenCalledWith("We'll ship your order again to the new address at no cost."));
    expect(calls.at(-1)?.body).toMatchObject({ reship: true, addressId: "11" });

    fireEvent.click(screen.getByRole("button", { name: "Refund me instead" }));
    await waitFor(() => expect(done).toHaveBeenCalledWith("Your refund is on the way."));
    expect(calls.at(-1)?.body).toMatchObject({ reship: false });
    expect(calls.at(-1)?.body?.addressId).toBeUndefined();

    routes = [
      { path: "/api/buyer/v1/addresses", body: addresses },
      {
        method: "POST",
        path: "/api/buyer/v1/aftersales/AS9/redelivery",
        status: 409,
        body: { code: "AFTERSALE_STATE_INVALID", message: "This request can't be changed right now. Please refresh." },
      },
    ];
    fireEvent.click(screen.getByRole("button", { name: "Refund me instead" }));
    expect(await screen.findByRole("alert")).toBeTruthy();
  });

  it("没有地址时引导添加地址，重发按钮不可用", async () => {
    routes = [{ path: "/api/buyer/v1/addresses", body: [] }];
    render(<RedeliveryChoice aftersaleNo="AS9" onDone={vi.fn()} />);
    expect((await screen.findByRole("link", { name: "Add an address" })).getAttribute("href")).toBe("/account/addresses");
    expect((screen.getByRole("button", { name: "Ship it again for free" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("售后详情按动作 CHOOSE_REDELIVERY 展示选择", async () => {
    routes = [
      { path: "/api/buyer/v1/addresses", body: addresses },
      {
        path: "/api/buyer/v1/aftersales/AS9",
        body: {
          summary: {
            aftersaleNo: "AS9",
            orderNo: "S1",
            type: "REFUND_ONLY_SHIPPED",
            status: "WAIT_SELLER_AUDIT",
            applyAmount: { amount: "15.00", currency: "USD" },
            nodeDeadlineAt: "2026-11-10T00:00:00Z",
          },
          items: [],
          gifts: [],
          timeline: [],
          actions: ["CHOOSE_REDELIVERY", "ESCALATE"],
        },
      },
    ];
    render(<ReturnDetailView aftersaleNo="AS9" />);
    expect(await screen.findByText("Your package couldn't be delivered")).toBeTruthy();
  });
});
