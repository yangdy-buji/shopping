import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { useState } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { PaymentMethods } from "@/components/account/payment-methods";
import { cardLabel, expiryLabel } from "@/lib/payment-methods";
import { checkoutPage } from "@/lib/trade.fixture";
import { CheckoutView } from "./checkout-view";
import { NEW_CARD, paymentMethodBody, SavedPaymentPicker, type PaymentChoice } from "./saved-payment-methods";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

const stripe = {
  createConfirmationToken: vi.fn(async () => ({ confirmationToken: { id: "ctoken_9" } })),
  handleNextAction: vi.fn(async () => ({})),
};
const elements = { submit: vi.fn(async () => ({})) };
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children, options }: { children: React.ReactNode; options: { setupFutureUsage?: string } }) => (
    <div data-testid="stripe-elements" data-sfu={options.setupFutureUsage ?? ""}>
      {children}
    </div>
  ),
  PaymentElement: () => <div data-testid="payment-element" />,
  useStripe: () => stripe,
  useElements: () => elements,
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};

const card = (over: Record<string, unknown> = {}) => ({
  id: "77",
  method: "CARD",
  brand: "visa",
  last4: "4242",
  expMonth: 3,
  expYear: 2031,
  isDefault: true,
  usedBySubscription: false,
  ...over,
});

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  stripe.createConfirmationToken.mockClear();
  vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_123");
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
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
  vi.unstubAllEnvs();
});

describe("已保存的支付方式", () => {
  it("卡面文案与提交体", () => {
    expect(cardLabel({ brand: "visa", last4: "4242", method: "CARD" }, testT("lib.paymentMethods"))).toBe("Visa ending in 4242");
    expect(cardLabel({ brand: "amex", last4: "0005", method: "APPLE_PAY" }, testT("lib.paymentMethods"))).toBe("American Express ending in 0005 (Apple Pay)");
    expect(cardLabel({ brand: undefined, last4: undefined, method: "GOOGLE_PAY" }, testT("lib.paymentMethods"))).toBe("Card ending in •••• (Google Pay)");
    expect(expiryLabel({ expMonth: 3, expYear: 2031 }, testT("lib.paymentMethods"))).toBe("Expires 03/2031");
    expect(expiryLabel({ expMonth: undefined, expYear: 2031 }, testT("lib.paymentMethods"))).toBe("");
    expect(paymentMethodBody({ savedMethodId: "77", saveCard: false })).toEqual({ methodType: "CARD", savedMethodId: "77" });
    expect(paymentMethodBody({ savedMethodId: null, saveCard: true }, "ct")).toEqual({
      methodType: "CARD",
      confirmationRef: "ct",
      savePaymentMethod: true,
    });
    expect(paymentMethodBody(NEW_CARD, "ct")).toEqual({ methodType: "CARD", confirmationRef: "ct" });
  });

  it("选择器：默认选中默认卡，可换新卡并勾选保存", async () => {
    serve({ path: "/api/buyer/v1/payment-methods", body: [card({ isDefault: false, id: "70", last4: "1111" }), card()] });
    let latest: PaymentChoice = NEW_CARD;
    function Host() {
      const [c, setC] = useState<PaymentChoice>(NEW_CARD);
      latest = c;
      return <SavedPaymentPicker value={c} onChange={setC} />;
    }
    render(<Host />);
    await waitFor(() => expect(latest.savedMethodId).toBe("77"));
    fireEvent.click(screen.getByLabelText("Use a new card"));
    fireEvent.click(screen.getByLabelText("Save this card for future purchases"));
    expect(latest).toEqual({ savedMethodId: null, saveCard: true });
    fireEvent.click(screen.getByLabelText(/ending in 1111/));
    expect(latest).toEqual({ savedMethodId: "70", saveCard: false });
  });

  it("结算页用已保存的卡付款：不生成确认令牌，提交 savedMethodId，3DS 后进入结果页", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/payment-methods", body: [card()] },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      {
        method: "POST",
        path: "/api/buyer/v1/checkout/sessions/sid-1/submit",
        body: { parentOrderNo: "P9", paymentStatus: "REQUIRES_ACTION", nextActionClientSecret: "pi_s" },
      },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText("Visa ending in 4242");
    await waitFor(() => expect((screen.getByLabelText(/Visa ending in 4242/) as HTMLInputElement).checked).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P9"));
    expect(stripe.createConfirmationToken).not.toHaveBeenCalled();
    expect(stripe.handleNextAction).toHaveBeenCalledWith({ clientSecret: "pi_s" });
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body?.paymentMethod).toEqual({ methodType: "CARD", savedMethodId: "77" });
  });

  it("结算页新卡勾选保存：Payment Element 带 setup_future_usage，提交 savePaymentMethod", async () => {
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/payment-methods", body: [] },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P8", paymentStatus: "SUCCEEDED" } },
    );
    render(<CheckoutView sid="sid-1" />);
    fireEvent.click(await screen.findByLabelText("Save this card for future purchases"));
    expect(screen.getByTestId("stripe-elements").getAttribute("data-sfu")).toBe("on_session");
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P8"));
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body?.paymentMethod).toEqual({
      methodType: "CARD",
      confirmationRef: "ctoken_9",
      savePaymentMethod: true,
    });
  });

  it("账号页：设为默认与删除", async () => {
    serve(
      { path: "/api/buyer/v1/payment-methods", body: [card(), card({ id: "70", last4: "1111", isDefault: false })] },
      { method: "POST", path: "/api/buyer/v1/payment-methods/70/default", status: 204 },
      { method: "DELETE", path: "/api/buyer/v1/payment-methods/77", status: 204 },
    );
    render(<PaymentMethods />);
    expect(await screen.findByText("Default")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Make default" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/70/default"))).toBe(true));
    expect(await screen.findByText("Default card updated.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Remove Visa ending in 4242" }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path.endsWith("/payment-methods/77"))).toBe(true));
    expect(await screen.findByText("Card removed.")).toBeTruthy();
  });

  it("账号页：没有已保存的卡", async () => {
    serve({ path: "/api/buyer/v1/payment-methods", body: [] });
    render(<PaymentMethods />);
    expect(await screen.findByText("No saved cards")).toBeTruthy();
  });
});
