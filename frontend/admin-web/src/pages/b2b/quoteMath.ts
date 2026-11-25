import { formatMoney } from "@yuanyuan/api-client";

/** 与后端 QuoteMath 同一套数：单价最多 4 位小数、0–100 万；数量 1–10 亿；行小计 HALF_UP 到 2 位，总计为小计之和。 */
export const PRICE = /^\d{1,7}(\.\d{1,4})?$/;
export const MAX_QUANTITY = 1_000_000_000;
const MAX_PRICE_UNITS = 10_000_000_000n; // 100 万 × 10⁴

function priceUnits(price?: string | null): bigint | undefined {
  const v = (price ?? "").trim();
  if (!PRICE.test(v)) return undefined;
  const [int, frac = ""] = v.split(".");
  const units = BigInt(int!) * 10_000n + BigInt(frac.padEnd(4, "0"));
  return units <= MAX_PRICE_UNITS ? units : undefined;
}

export const validPrice = (price?: string | null) => priceUnits(price) !== undefined;

/** 行小计（分）；单价或数量不合规返回 undefined。定点整数算，不经过浮点。只作页面预估，以后端为准。 */
export function lineCents(price?: string | null, quantity?: number | null): bigint | undefined {
  const units = priceUnits(price);
  if (units === undefined || !Number.isInteger(quantity) || quantity! < 1 || quantity! > MAX_QUANTITY) return undefined;
  return (units * BigInt(quantity!) + 50n) / 100n;
}

/** 总计（分）；有一行算不出来就不给总计。 */
export function totalCents(lines: { unitPrice?: string | null; quantity?: number | null }[]): bigint | undefined {
  let sum = 0n;
  for (const l of lines) {
    const c = lineCents(l.unitPrice, l.quantity);
    if (c === undefined) return undefined;
    sum += c;
  }
  return sum;
}

export function formatCents(cents?: bigint): string {
  if (cents === undefined) return "—";
  return formatMoney({ amount: `${cents / 100n}.${String(cents % 100n).padStart(2, "0")}`, currency: "USD" });
}
