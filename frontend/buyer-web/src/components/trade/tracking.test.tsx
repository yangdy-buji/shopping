import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ShipmentTracking } from "./tracking-view";

type Route = { method?: string; path: string; status?: number; body?: unknown };
const calls: { method: string; path: string; body?: unknown }[] = [];

function serve(...routes: Route[]) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.endsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
}

const pkg = {
  packageNo: "PK1",
  carrierCode: "USPS",
  carrierName: "USPS",
  trackingNo: "9400111",
  trackingUrl: "https://tools.usps.com/go/TrackConfirmAction?tLabels=9400111",
  trackStatus: "IN_TRANSIT",
  estimatedDelivery: "2026-12-12",
  itemIds: ["1"],
  events: [
    { eventTime: "2026-12-10T10:00:00Z", status: "IN_TRANSIT", description: "Arrived at facility", location: "OAKLAND, CA" },
    { eventTime: "2026-12-09T10:00:00Z", status: "PRE_TRANSIT" },
  ],
};

const notice = {
  deliveryNo: "DL1",
  seq: 1,
  originalShipBy: "2026-12-09",
  newShipBy: "2026-12-16",
  consentRequired: false,
  consentDeadlineAt: "2026-12-12T08:00:00Z",
  respondable: true,
  canCancel: true,
  outcome: "PENDING",
};

describe("物流与延迟通知", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    calls.length = 0;
  });

  it("逐包裹展示承运商、运单号链接、预计送达与轨迹；揽收前不展示运单号", async () => {
    serve(
      { path: "/orders/S1/tracking", body: [pkg, { packageNo: "PK2", carrierName: "UPS", trackStatus: "DELIVERED", deliveredAt: "2026-12-11T10:00:00Z", events: [] }, { packageNo: "PK3", carrierName: "USPS", trackStatus: "PRE_TRANSIT", events: [] }] },
      { path: "/orders/S1/delay-notices", body: [] },
    );
    render(<ShipmentTracking orderNo="S1" />);
    expect(await screen.findByText("Package 1 of 3 · In transit")).toBeTruthy();
    expect(screen.getByRole("link", { name: "9400111" }).getAttribute("href")).toContain("tLabels=9400111");
    expect(screen.getByText("Arrived at facility")).toBeTruthy();
    expect(screen.getByText("Label created")).toBeTruthy();
    expect(screen.getByText(/Estimated delivery/)).toBeTruthy();
    expect(screen.getByText("Package 2 of 3 · Delivered")).toBeTruthy();
    expect(screen.getAllByText(/Label created, waiting for pickup/)).toHaveLength(2);
  });

  it("延迟通知：同意等待与取消；失败显示原因；无数据不渲染", async () => {
    serve(
      { path: "/orders/S1/tracking", body: [] },
      { path: "/orders/S1/delay-notices", body: [notice, { ...notice, deliveryNo: "DL2", consentRequired: true, newShipBy: undefined }] },
      { method: "POST", path: "/orders/S1/delay-notices/respond", body: { ...notice, respondable: false, canCancel: true, response: "CONSENT", outcome: "CONSENTED" } },
    );
    render(<ShipmentTracking orderNo="S1" />);
    expect(await screen.findByText(/The new expected ship date is/)).toBeTruthy();
    expect(screen.getByText(/We can't give a new ship date yet/)).toBeTruthy();
    expect(screen.getByText(/or the items will be canceled and refunded/)).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: "Wait for it" })[0]);
    expect(await screen.findByText("You agreed to wait.")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ deliveryNo: "DL1", seq: 1, response: "CONSENT" });
    cleanup();

    serve(
      { path: "/orders/S2/tracking", body: [] },
      { path: "/orders/S2/delay-notices", body: [notice] },
      { method: "POST", path: "/orders/S2/delay-notices/respond", status: 409, body: { code: "FUL_DELAY_RESPONSE_CLOSED", message: "This delay notice can no longer be answered." } },
    );
    render(<ShipmentTracking orderNo="S2" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel for a full refund" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel and refund" }));
    expect(await screen.findByText("This delay notice can no longer be answered.")).toBeTruthy();
    cleanup();

    serve({ path: "/orders/S3/tracking", status: 500, body: {} }, { path: "/orders/S3/delay-notices", body: { not: "array" } });
    const { container } = render(<ShipmentTracking orderNo="S3" />);
    await waitFor(() => expect(calls.filter((c) => c.path.includes("/S3/")).length).toBe(2));
    expect(container.innerHTML).toBe("");
  });

  it("已取消的通知显示结果", async () => {
    serve(
      { path: "/orders/S4/tracking", body: [] },
      { path: "/orders/S4/delay-notices", body: [{ ...notice, respondable: false, canCancel: false, response: "CANCEL", outcome: "DECLINED" }] },
    );
    render(<ShipmentTracking orderNo="S4" />);
    expect(await screen.findByText(/You chose to cancel/)).toBeTruthy();
  });
});
