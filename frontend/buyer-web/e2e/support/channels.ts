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

/** 付款风控计数键的确切形状（同 scripts/demo/iteration-3.py）：pay:fail | pay:block : 维度 : 32 位十六进制值哈希。别的键一律不碰。 */
const PAY_RISK_KEY = /^pay:(fail|block):[A-Za-z_]+:[0-9a-f]{32}$/;

/**
 * 清掉 stripe-mock 阶段累积的付款风控计数（变更 iteration-5 #455）：stripe-mock 的同步确认每单都记一次付款失败、卡指纹固定，全量连跑中后面的 PayPal 单被 PAY_RISK_REJECTED。
 * 只删 pay:fail:* 与 pay:block:*，不 FLUSH（会话也在这个 Redis 里），清理范围同 iteration-3 演示（变更 iteration-3 #141）。
 * 只对白名单里的 compose 项目执行，没配 E2E_COMPOSE_PROJECT 时什么都不做。失败计数是防盗卡测试的设计行为，不为测试放宽阈值。
 *
 * @returns 删除的键数
 */
export function clearPayRiskCounters(): number {
  if (!COMPOSE_PROJECT) return 0;
  if (!/^(shop|shop-staging|shop-e2e|i3reh)$/.test(COMPOSE_PROJECT)) throw new Error(`unexpected compose project: ${COMPOSE_PROJECT}`);
  const container = `${COMPOSE_PROJECT}-redis-1`;
  let removed = 0;
  for (const pattern of ["pay:fail:*", "pay:block:*"]) {
    const keys = execFileSync("docker", ["exec", container, "redis-cli", "--scan", "--pattern", pattern], { encoding: "utf8" })
      .split("\n")
      .filter((k) => PAY_RISK_KEY.test(k));
    for (let i = 0; i < keys.length; i += 100) {
      execFileSync("docker", ["exec", container, "redis-cli", "DEL", ...keys.slice(i, i + 100)], { stdio: "ignore" });
    }
    removed += keys.length;
  }
  return removed;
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
