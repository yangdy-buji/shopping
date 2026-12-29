import { request } from "@yuanyuan/api-client";
import { clientTypeHeader } from "./device";

/**
 * PayPal（迭代 5 切片 5E；支付“PayPal 渠道（一期，直连）”）：买家点 PayPal → 后端按当前应付金额建 PayPal 订单（落单前）→ 买家在 PayPal 批准
 * → 带 PayPal 订单号提交订单（methodType = PAYPAL）→ 后端核对金额与归属后 capture。
 *
 * 环境（GET /payment-methods/options 的 clientConfig.environment）：
 * - live / sandbox：加载 PayPal JS SDK（www.paypal.com/sdk/js），Buttons 的 createOrder / onApprove 接后端
 * - mock（dev / staging 对接 paypal-mock）：SDK 连不到模拟服务，改为在弹窗打开模拟服务的批准页（后端返回的 approveUrl），
 *   批准页用 postMessage 通知本页；只接受来自 approveUrl 同源的消息
 */

const BUYER = "/api/buyer/v1";

export interface PaymentOption {
  method?: string;
  provider?: string;
  clientConfig?: Record<string, string>;
}

export interface PayPalOrder {
  provider?: string;
  orderId?: string;
  approveUrl?: string;
}

export type PayPalEnvironment = "live" | "sandbox" | "mock";

export interface PayPalConfig {
  clientId: string;
  environment: PayPalEnvironment;
}

export const paypalApi = {
  // 带发起端（手机浏览器 h5）：服务端按端只列能付的方式（手机浏览器不列微信扫码，微信内置浏览器不列支付宝）
  // of：结算会话或待付款父单，服务端据此去掉收不了入驻商家货款的方式
  options: (amount: string, of: { checkout: string } | { parentOrderNo: string }) =>
    request<PaymentOption[]>(`${BUYER}/payment-methods/options?${new URLSearchParams({ amount, ...of })}`, {
      headers: clientTypeHeader(),
    }),
  checkoutOrder: (sid: string, submitToken: string) =>
    request<PayPalOrder>(`${BUYER}/checkout/sessions/${encodeURIComponent(sid)}/paypal-order`, {
      method: "POST",
      body: { submitToken },
    }),
  repayOrder: (parentOrderNo: string) =>
    request<PayPalOrder>(`${BUYER}/orders/parents/${encodeURIComponent(parentOrderNo)}/paypal-order`, {
      method: "POST",
      body: {},
    }),
};

/** 收银台选项里的 PayPal 配置；没有 PayPal（未配置凭证、金额超出路由范围、接口失败）返回 null。 */
export function paypalConfig(options: PaymentOption[] | null | undefined): PayPalConfig | null {
  const o = (options ?? []).find((x) => x?.method === "PAYPAL" && x?.provider === "paypal");
  if (!o) return null;
  const env = o.clientConfig?.environment;
  return {
    clientId: o.clientConfig?.clientId ?? "",
    environment: env === "live" || env === "sandbox" ? env : "mock",
  };
}

/** 提交订单的 paymentMethod 字段（PayPal 订单号作确认凭证）。 */
export function paypalMethodBody(orderId: string) {
  return { methodType: "PAYPAL", confirmationRef: orderId };
}

/** 批准页消息（paypal-mock 的 /checkoutnow 页面发出）。 */
interface MockMessage {
  source?: string;
  status?: string;
  orderID?: string;
}

/**
 * 模拟环境：在已打开的弹窗里加载批准页，等待批准结果。只接受 approveUrl 同源、来源标记为 paypal-mock 且订单号一致的消息；
 * 买家取消或关闭弹窗时 reject("canceled")。
 */
export function approveInPopup(popup: Window, approveUrl: string, orderId: string, win: Window = window): Promise<string> {
  const origin = new URL(approveUrl).origin;
  return new Promise((resolve, reject) => {
    let timer: ReturnType<typeof setInterval> | undefined;
    const done = () => {
      win.removeEventListener("message", onMessage);
      if (timer) clearInterval(timer);
    };
    const onMessage = (e: MessageEvent<MockMessage>) => {
      if (e.origin !== origin || e.data?.source !== "paypal-mock" || e.data?.orderID !== orderId) return;
      done();
      if (e.data.status === "approved") resolve(orderId);
      else reject(new Error("canceled"));
    };
    win.addEventListener("message", onMessage);
    timer = setInterval(() => {
      if (popup.closed) {
        done();
        reject(new Error("canceled"));
      }
    }, 500);
    popup.location.href = approveUrl;
  });
}

// ---------- PayPal JS SDK（live / sandbox） ----------

/** SDK 的最小类型（只用到 Buttons）。 */
export interface PayPalNamespace {
  Buttons: (opts: {
    style?: Record<string, unknown>;
    createOrder: () => Promise<string>;
    onApprove: (data: { orderID: string }) => Promise<void>;
    onCancel?: () => void;
    onError?: (err: unknown) => void;
  }) => { render: (el: HTMLElement) => Promise<void>; close?: () => void };
}

let sdk: Promise<PayPalNamespace> | undefined;

/** SDK 地址：只带公开的 client-id；币种 USD、立即扣款（intent = capture，与后端建单一致）、只要按钮组件。 */
export function sdkUrl(clientId: string): string {
  const q = new URLSearchParams({ "client-id": clientId, currency: "USD", intent: "capture", components: "buttons" });
  return `https://www.paypal.com/sdk/js?${q.toString()}`;
}

/**
 * 加载 PayPal JS SDK（结算 / 支付路由的严格 CSP：script-src 'strict-dynamic' 允许本站脚本插入；PayPal 来源由 proxy 按 PAYPAL_ENVIRONMENT 放行）。
 * data-csp-nonce 让 SDK 给它注入的样式与脚本带上同一 nonce（PayPal 文档“Content Security Policy”）。
 */
export function loadPayPalSdk(clientId: string, doc: Document = document): Promise<PayPalNamespace> {
  sdk ??= new Promise((resolve, reject) => {
    const s = doc.createElement("script");
    s.src = sdkUrl(clientId);
    s.async = true;
    const nonce = doc.querySelector<HTMLScriptElement>("script[nonce]")?.nonce;
    if (nonce) {
      s.nonce = nonce;
      s.setAttribute("data-csp-nonce", nonce);
    }
    s.onload = () => {
      const pp = (globalThis as unknown as { paypal?: PayPalNamespace }).paypal;
      if (pp) resolve(pp);
      else reject(new Error("PayPal SDK unavailable"));
    };
    s.onerror = () => {
      sdk = undefined;
      reject(new Error("PayPal SDK failed to load"));
    };
    doc.head.appendChild(s);
  });
  return sdk;
}
