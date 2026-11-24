/**
 * RFC 4122 v4。crypto.randomUUID 只在安全上下文（https、localhost）有：用 http 打开的内网后台与站点没有，
 * 退回到处处都有的 crypto.getRandomValues。页面代码一律用它，不要直接调 crypto.randomUUID（ESLint 拦）。
 */
export function randomUuid(): string {
  if (typeof crypto.randomUUID === "function") return crypto.randomUUID();
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6]! & 0x0f) | 0x40;
  b[8] = (b[8]! & 0x3f) | 0x80;
  const hex = Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
