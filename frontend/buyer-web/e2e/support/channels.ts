import { createHmac, randomUUID } from "node:crypto";
import { execFileSync } from "node:child_process";

/**
 * 本地模拟的外部渠道（只用于 dev / staging 的 E2E，不连真实 Stripe / EasyPost）：
 * - 付款：stripe-mock 阶段用 webhook 签名密钥自签 payment_intent.succeeded（同 scripts/demo/iteration-2.py）。
 *   PaymentIntent id 不经任何业务接口暴露，经 `docker exec {E2E_COMPOSE_PROJECT}-mysql-1` 只读查询；数据库密码经子进程环境传入。
 * - 轨迹：easypost-mock 的 /_mock/trackers/{运单号}/advance 推进，模拟服务自签投递 webhook 到网关。
 *
 * 需要：E2E_STRIPE_WEBHOOK_SECRET（~/.config/yuanyuan/{env}.secrets 的 STRIPE_WEBHOOK_SECRET）、E2E_EASYPOST_MOCK_URL
 * （dev http://localhost:12112）、E2E_COMPOSE_PROJECT（shop、shop-staging，或本地预演容器前缀 i3reh）；可选 E2E_DB_PASSWORD（缺省 shop）。
 */
export const STRIPE_WEBHOOK_SECRET = process.env.E2E_STRIPE_WEBHOOK_SECRET;
export const EASYPOST_MOCK = process.env.E2E_EASYPOST_MOCK_URL;
export const COMPOSE_PROJECT = process.env.E2E_COMPOSE_PROJECT;
export const CHANNELS_READY = Boolean(STRIPE_WEBHOOK_SECRET && EASYPOST_MOCK && COMPOSE_PROJECT);

/** 只读查询一个值（只允许 SELECT 与订单号形式的参数）。 */
function scalar(sql: string): string {
  if (!/^(shop|shop-staging|shop-e2e|i3reh)$/.test(COMPOSE_PROJECT ?? "")) throw new Error(`unexpected compose project: ${COMPOSE_PROJECT}`);
  if (!/^\s*SELECT\s/i.test(sql) || sql.includes(";")) throw new Error("only a single SELECT is allowed");
  return execFileSync(
    "docker",
    ["exec", "-e", "MYSQL_PWD", `${COMPOSE_PROJECT}-mysql-1`, "mysql", "-ushop", "-N", "-B", "shop", "-e", sql],
    { env: { ...process.env, MYSQL_PWD: process.env.E2E_DB_PASSWORD ?? "shop" }, encoding: "utf8" },
  ).trim();
}

export function paymentIntentOf(parentOrderNo: string): string {
  if (!/^P\d+$/.test(parentOrderNo)) throw new Error("unexpected parent order no");
  return scalar(
    "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no " +
      `WHERE o.parent_order_no = '${parentOrderNo}' ORDER BY t.attempt_no DESC LIMIT 1`,
  );
}

/** 自签 payment_intent.succeeded 投递到买家站同域的 /webhooks/stripe（经网关）。 */
export async function paySucceeded(buyerBase: string, parentOrderNo: string, amount: string) {
  const cents = Math.round(Number(amount) * 100);
  const payload = JSON.stringify({
    id: `evt_e2e_${randomUUID().slice(0, 12)}`,
    object: "event",
    api_version: "2026-09-30.preview",
    type: "payment_intent.succeeded",
    created: Math.floor(Date.now() / 1000),
    data: {
      object: {
        id: paymentIntentOf(parentOrderNo),
        object: "payment_intent",
        amount: cents,
        amount_received: cents,
        currency: "usd",
        status: "succeeded",
        latest_charge: `ch_e2e_${randomUUID().slice(0, 12)}`,
        metadata: {},
      },
    },
  });
  const ts = Math.floor(Date.now() / 1000);
  const sig = createHmac("sha256", STRIPE_WEBHOOK_SECRET!).update(`${ts}.${payload}`).digest("hex");
  const res = await fetch(`${buyerBase}/webhooks/stripe`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "Stripe-Signature": `t=${ts},v1=${sig}` },
    body: payload,
  });
  if (!res.ok) throw new Error(`stripe webhook → ${res.status} ${await res.text()}`);
}

/** 推进模拟物流轨迹；返回模拟服务投递 webhook 的 HTTP 状态。 */
export async function advanceTracking(trackingNo: string, status: string): Promise<number | undefined> {
  const res = await fetch(`${EASYPOST_MOCK}/_mock/trackers/${encodeURIComponent(trackingNo)}/advance?status=${status}`, {
    method: "POST",
  });
  if (!res.ok) throw new Error(`easypost-mock advance → ${res.status}`);
  const body = (await res.json()) as { webhook?: { status_code?: number } };
  return body.webhook?.status_code;
}
