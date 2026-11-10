"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { approveInPopup, loadPayPalSdk, type PayPalConfig, type PayPalOrder } from "@/lib/paypal";
import { useTranslations } from "next-intl";

/**
 * PayPal 支付按钮（迭代 5 切片 5E）。createOrder：后端按当前应付金额建 PayPal 订单；onApproved：买家批准后带订单号提交（结算页 submit / 重新支付 pay）。
 * - live / sandbox：PayPal JS SDK 的 Buttons（PayPal 自己的弹窗与登录）
 * - mock：本站按钮 → 先同步打开空白弹窗（避免被拦截）→ 建单 → 弹窗加载模拟批准页 → 等批准消息
 * 买家取消不提示错误；其他失败显示通用提示。
 */
export function PayPalButton({
  config,
  disabled,
  createOrder,
  onApproved,
  onError,
}: {
  config: PayPalConfig;
  disabled?: boolean;
  createOrder: () => Promise<PayPalOrder>;
  onApproved: (orderId: string) => Promise<void>;
  onError?: (message: string) => void;
}) {
  if (config.environment === "mock") {
    return <MockPayPalButton disabled={disabled} createOrder={createOrder} onApproved={onApproved} onError={onError} />;
  }
  return (
    <SdkPayPalButton config={config} disabled={disabled} createOrder={createOrder} onApproved={onApproved} onError={onError} />
  );
}

function MockPayPalButton({
  disabled,
  createOrder,
  onApproved,
  onError,
}: {
  disabled?: boolean;
  createOrder: () => Promise<PayPalOrder>;
  onApproved: (orderId: string) => Promise<void>;
  onError?: (message: string) => void;
}) {
  const tg = useTranslations("common");
  const t = useTranslations("trade.paypalButton");
  const [busy, setBusy] = useState(false);
  const start = async () => {
    // 先在点击的同一事件里打开弹窗（异步之后再开会被浏览器拦截）
    const popup = window.open("", "paypal-approve", "popup,width=480,height=640");
    if (!popup) {
      onError?.(t("allowPopups"));
      return;
    }
    setBusy(true);
    try {
      const order = await createOrder();
      if (!order.orderId || !order.approveUrl) throw new Error("PayPal order not created");
      const approved = await approveInPopup(popup, order.approveUrl, order.orderId);
      await onApproved(approved);
    } catch (e) {
      if (!popup.closed) popup.close();
      if (!(e instanceof Error && e.message === "canceled")) onError?.(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="space-y-1">
      <Button className="w-full" disabled={disabled} loading={busy} onClick={start} data-testid="paypal-button">{t("payWithPayPal")}</Button>
      <p className="text-xs text-ink-muted" data-testid="paypal-mock-note">{t("testModePayPalIsSimulated")}</p>
    </div>
  );
}

function SdkPayPalButton({
  config,
  disabled,
  createOrder,
  onApproved,
  onError,
}: {
  config: PayPalConfig;
  disabled?: boolean;
  createOrder: () => Promise<PayPalOrder>;
  onApproved: (orderId: string) => Promise<void>;
  onError?: (message: string) => void;
}) {
  const tg = useTranslations("common");
  const t = useTranslations("trade.paypalButton");
  const ref = useRef<HTMLDivElement>(null);
  const [failed, setFailed] = useState(false);
  // 最新回调放 ref：SDK 按钮只渲染一次，回调随结算页重算（新 submitToken）变化
  const handlers = useRef({ createOrder, onApproved, onError });
  useEffect(() => {
    handlers.current = { createOrder, onApproved, onError };
  }, [createOrder, onApproved, onError]);

  useEffect(() => {
    if (disabled || !config.clientId) return;
    let closed = false;
    let instance: { close?: () => void } | undefined;
    loadPayPalSdk(config.clientId).then(
      (pp) => {
        if (closed || !ref.current) return;
        instance = pp.Buttons({
          style: { layout: "horizontal", label: "paypal", tagline: false },
          createOrder: async () => {
            const o = await handlers.current.createOrder();
            if (!o.orderId) throw new Error("PayPal order not created");
            return o.orderId;
          },
          onApprove: (data) => handlers.current.onApproved(data.orderID),
          onError: (err) => handlers.current.onError?.(errorMessage(err, tg("genericError"))),
        });
        void (instance as { render: (el: HTMLElement) => Promise<void> }).render(ref.current);
      },
      () => setFailed(true),
    );
    return () => {
      closed = true;
      instance?.close?.();
    };
  }, [config.clientId, disabled, tg]);

  if (failed) {
    return (
      <p role="status" className="text-sm text-ink-muted">{t("payPalIsTemporarilyUnavailablePlease")}</p>
    );
  }
  return <div ref={ref} data-testid="paypal-sdk-buttons" aria-disabled={disabled} />;
}
