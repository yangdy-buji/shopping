"use client";

import { Elements, PaymentElement, useElements, useStripe } from "@stripe/react-stripe-js";
import type { Stripe } from "@stripe/stripe-js";
import { forwardRef, useImperativeHandle } from "react";
import { stripePromise, toMinorUnits } from "@/lib/stripe";

/** 父组件拿到的支付能力：生成确认令牌（卡号只到 Stripe）、处理 3DS 等下一步。 */
export interface PaymentHandle {
  createConfirmationToken: () => Promise<{ token?: string; error?: string }>;
  handleNextAction: (clientSecret: string) => Promise<{ error?: string }>;
}

/**
 * Stripe Payment Element（延迟创建 Intent：按当前应付金额初始化，每次重算后同步金额；先收集支付方式，点“支付”时生成 ConfirmationToken
 * 再提交订单）。卡、Apple Pay、Google Pay 都按卡处理（钱包是卡的形态）。未配置可发布密钥时显示“支付未配置”，不能提交。
 */
export const PaymentForm = forwardRef<PaymentHandle, { amount: string; currency?: string; saveCard?: boolean }>(function PaymentForm(
  { amount, currency = "usd", saveCard = false },
  ref,
) {
  const promise = stripePromise();
  if (!promise) {
    return (
      <div role="status" className="rounded border border-line p-4 text-sm" data-testid="payment-unconfigured">
        Payment isn&apos;t configured in this environment. You can review your order, but you can&apos;t pay yet.
      </div>
    );
  }
  const cents = Math.max(toMinorUnits(amount || "0"), 50);
  return (
    <Elements
      stripe={promise}
      // 勾选“保存此卡”时确认令牌须带同样的 setup_future_usage（与服务端创建 PaymentIntent 时一致，切片 P A28）
      options={{
        mode: "payment",
        amount: cents,
        currency: currency.toLowerCase(),
        paymentMethodCreation: "manual",
        ...(saveCard ? { setupFutureUsage: "on_session" as const } : {}),
      }}
    >
      <Inner ref={ref} />
    </Elements>
  );
});

const Inner = forwardRef<PaymentHandle>(function Inner(_props, ref) {
  const stripe = useStripe();
  const elements = useElements();
  useImperativeHandle(ref, () => ({
    async createConfirmationToken() {
      if (!stripe || !elements) return { error: "Payment form is still loading." };
      const submitted = await elements.submit();
      if (submitted.error) return { error: submitted.error.message };
      const r = await (stripe as Stripe).createConfirmationToken({ elements });
      if (r.error) return { error: r.error.message };
      return { token: r.confirmationToken?.id };
    },
    async handleNextAction(clientSecret: string) {
      if (!stripe) return { error: "Payment form is still loading." };
      const r = await stripe.handleNextAction({ clientSecret });
      return r.error ? { error: r.error.message } : {};
    },
  }));
  return <PaymentElement options={{ layout: "tabs" }} />;
});
