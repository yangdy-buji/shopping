import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { completedRefundText, serviceStatusText, slotText } from "@/lib/services";
import { CheckoutServices, ServiceOptionsCard, ServiceOrderView } from "./services";

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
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

const order = {
  workOrderNo: "WO1",
  orderNo: "O1",
  itemId: "9",
  title: "Install",
  status: "PENDING_SCHEDULE",
  bookable: true,
  reschedulable: false,
  onHold: false,
};

describe("helpers", () => {
  it("formats slots and statuses", () => {
    expect(slotText({ date: "2026-11-08", start: "08:00", end: "12:00" }, testT("lib.services"))).toBe("Sun, Nov 8 · 8:00 AM – 12:00 PM");
    expect(slotText({ date: "2026-11-08", start: "16:00", end: "20:00" }, testT("lib.services"))).toBe("Sun, Nov 8 · 4:00 PM – 8:00 PM");
    expect(serviceStatusText("DISPATCHED", testT("lib.services"))).toBe("Provider assigned");
    expect(completedRefundText("NEVER", testT("lib.services"))).toContain("isn't refunded");
  });
});

describe("ServiceOptionsCard", () => {
  it("renders nothing without services", async () => {
    serve({ path: "/api/buyer/v1/offers/1/services", body: [] });
    const { container } = render(<ServiceOptionsCard offerId="1" selected={[]} onChange={() => {}} />);
    await waitFor(() => expect(calls.length).toBe(1));
    expect(container.querySelector("section")).toBeNull();
  });

  it("keeps one service per exclusive group and greys out uncovered ones", async () => {
    serve({
      path: "/api/buyer/v1/offers/1/services",
      body: [
        { serviceOfferId: "10", title: "Delivery and install", mode: "OPTIONAL", exclusiveGroup: "I", covered: true },
        { serviceOfferId: "11", title: "Install", mode: "OPTIONAL", exclusiveGroup: "I", covered: true },
        { serviceOfferId: "12", title: "Haul away", mode: "OPTIONAL", covered: false },
      ],
    });
    const onChange = vi.fn();
    render(<ServiceOptionsCard offerId="1" selected={["10"]} onChange={onChange} />);
    fireEvent.click(await screen.findByLabelText("Install"));
    expect(onChange).toHaveBeenCalledWith(["11"]);
    expect((screen.getByLabelText("Haul away") as HTMLInputElement).disabled).toBe(true);
    expect(screen.getByText("Not available at this ZIP code")).toBeTruthy();
  });
});

describe("CheckoutServices", () => {
  it("toggles a service and holds a slot", async () => {
    const apply = vi.fn(async () => undefined);
    render(
      <CheckoutServices
        apply={apply}
        component={{
          id: "services",
          data: {
            options: [{ lineKey: "L", serviceOfferId: "10", title: "Delivery and install", mode: "OPTIONAL", selected: true, covered: true, requiresSlot: true }],
            slotPickers: [
              {
                serviceLineKey: "L:10",
                serviceName: "Delivery and install",
                selectedSlotId: null,
                slots: [
                  { slotId: "7", date: "2026-11-08", start: "08:00", end: "12:00", available: true },
                  { slotId: "8", date: "2026-11-08", start: "16:00", end: "20:00", available: false },
                ],
              },
            ],
          },
        }}
      />,
    );
    fireEvent.click(screen.getByLabelText("Sun, Nov 8 · 8:00 AM – 12:00 PM"));
    expect(apply).toHaveBeenCalledWith([{ type: "HOLD_SLOT", serviceLineKey: "L:10", slotId: "7" }]);
    expect((screen.getByLabelText("Sun, Nov 8 · 4:00 PM – 8:00 PM") as HTMLInputElement).disabled).toBe(true);
    fireEvent.click(screen.getByLabelText("Delivery and install"));
    expect(apply).toHaveBeenCalledWith([{ type: "TOGGLE_SERVICE", lineKey: "L", serviceOfferId: "10", selected: false }]);
  });
});

describe("ServiceOrderView", () => {
  it("books a slot when bookable", async () => {
    serve(
      { path: "/api/buyer/v1/service-orders/WO1", body: { workOrder: order, timeline: [] } },
      { path: "/api/buyer/v1/service-orders/WO1/slots", body: [{ slotId: "7", date: "2026-11-08", start: "08:00", end: "12:00", available: true }] },
      { method: "POST", path: "/api/buyer/v1/service-orders/WO1/schedule", body: { ...order, status: "DISPATCHED" } },
    );
    render(<ServiceOrderView workOrderNo="WO1" />);
    fireEvent.click(await screen.findByRole("button", { name: /8:00 AM/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/schedule"))).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ slotId: "7" });
  });

  it("offers only a problem report once completed", async () => {
    serve({ path: "/api/buyer/v1/service-orders/WO1", body: { workOrder: { ...order, status: "COMPLETED", bookable: false }, timeline: [] } });
    render(<ServiceOrderView workOrderNo="WO1" />);
    expect(await screen.findByRole("button", { name: "Report a problem with this service" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Cancel this service" })).toBeNull();
  });

  it("shows completion photos through their signed urls, not other proofs", async () => {
    serve({
      path: "/api/buyer/v1/service-orders/WO1",
      body: {
        workOrder: { ...order, status: "COMPLETED", bookable: false },
        timeline: [],
        proofs: [
          { proofType: "AFTER_PHOTO", url: "https://s3.test/a.jpg?sig=1" },
          { proofType: "SIGNATURE", url: "https://s3.test/s.jpg?sig=2" },
        ],
      },
    });
    render(<ServiceOrderView workOrderNo="WO1" />);
    const photo = await screen.findByAltText("Completion photo 1");
    expect(photo.getAttribute("src")).toBe("https://s3.test/a.jpg?sig=1");
    expect(screen.queryByAltText("Completion photo 2")).toBeNull();
  });

  it("explains the 24-hour rule when it can't be changed", async () => {
    serve({ path: "/api/buyer/v1/service-orders/WO1", body: { workOrder: { ...order, status: "DISPATCHED", bookable: false, reschedulable: false }, timeline: [] } });
    render(<ServiceOrderView workOrderNo="WO1" />);
    expect(await screen.findByText(/within 24 hours/)).toBeTruthy();
  });
});
