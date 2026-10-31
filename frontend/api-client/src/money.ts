/** 金额对象（API 与鉴权规范 §2）：amount 为字符串，避免浮点误差；前端只做展示，不做金额运算。 */
export interface Money {
  amount: string;
  currency: string;
}

const formatters = new Map<string, Intl.NumberFormat>();

export function formatMoney(m: Money, locale = "en-US"): string {
  const key = locale + m.currency;
  let f = formatters.get(key);
  if (!f) {
    f = new Intl.NumberFormat(locale, { style: "currency", currency: m.currency });
    formatters.set(key, f);
  }
  // Intl 接受字符串形式的十进制数，不经过 Number 转换（ES2023 起支持字符串精确格式化）
  return f.format(m.amount as unknown as number);
}
