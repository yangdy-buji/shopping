import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PaymentForm } from "./payment-form";

vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children, options }: { children: React.ReactNode; options: Record<string, unknown> }) => (
    <div data-testid="stripe-elements" data-options={JSON.stringify(options)}>
      {children}
    </div>
  ),
  PaymentElement: () => <div data-testid="payment-element" />,
  useStripe: () => ({}),
  useElements: () => ({}),
}));

beforeEach(() => vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_123"));
afterEach(() => {
  cleanup();
  vi.unstubAllEnvs();
});

const options = () => JSON.parse(screen.getByTestId("stripe-elements").getAttribute("data-options") ?? "{}");

describe("PaymentForm", () => {
  // 服务端按 allowed_payment_method_types=[card] 创建 PaymentIntent：Elements 须同样只收卡（钱包也是卡），
  // 否则 Stripe 拒绝确认（“collected … using automatic payment methods”），且组件会列出 Klarna、Cash App 等不支持的方式
  it("只收集卡类支付方式，与服务端 PaymentIntent 一致", () => {
    render(<PaymentForm amount="24.96" />);
    expect(options()).toMatchObject({ mode: "payment", amount: 2496, currency: "usd", paymentMethodTypes: ["card"] });
  });
});
