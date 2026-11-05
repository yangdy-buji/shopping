import { expect, type Page } from "@playwright/test";

/**
 * 走查用的页面健康检查（功能验证 D，变更 iteration-5 #394）：前端报错、接口 4xx / 5xx、空白页、未渲染的占位符。
 * 只收集，由 expectHealthy 在页面就绪后统一断言，失败信息列出全部问题。
 */
export interface Watch {
  problems: string[];
  /** 这些接口的 4xx 是预期的（如游客查会话 401）。 */
  allow: RegExp[];
}

const ALWAYS_ALLOWED = [/\/auth\/session/, /\/admin\/v1\/session/];

export function watch(page: Page, allow: RegExp[] = []): Watch {
  const w: Watch = { problems: [], allow: [...ALWAYS_ALLOWED, ...allow] };
  page.on("pageerror", (e) => w.problems.push(`pageerror: ${e.message.slice(0, 200)}`));
  page.on("console", (m) => {
    // 接口失败由 response 判定（可放行预期的状态）；种子数据的占位图片域名解析不了不算页面问题
    if (m.type() === "error" && !/Failed to load resource/.test(m.text())) w.problems.push(`console: ${m.text().slice(0, 200)}`);
  });
  page.on("response", (r) => {
    const url = r.url();
    if (r.status() < 400 || !url.includes("/api/") || w.allow.some((a) => a.test(url))) return;
    w.problems.push(`${r.status()} ${r.request().method()} ${new URL(url).pathname}`);
  });
  return w;
}

/** 可见文本里不应出现的东西：占位符没替换、JS 空值、Invalid Date。 */
const BAD_TEXT = /\{\{|\bundefined\b|\bNaN\b|\[object Object\]|Invalid Date/;
/** 买家端不应出现错误码或枚举原文（如 WAIT_SHIP、TRADE_X_Y）。 */
const RAW_CODE = /\b[A-Z][A-Z0-9]+_[A-Z0-9_]+\b/;

export async function expectHealthy(page: Page, w: Watch, what: string, opts: { rawCodes?: boolean; badText?: boolean } = {}) {
  await page.waitForLoadState("networkidle", { timeout: 10_000 }).catch(() => undefined);
  const main = page.locator("main").first();
  await expect(main, `${what}：有 <main>`).toBeVisible();
  const text = (await main.innerText()).trim();
  expect(text.length, `${what}：不应是空白页`).toBeGreaterThan(8);
  if (opts.badText !== false) expect(text.match(BAD_TEXT)?.[0], `${what}：未渲染文本`).toBeUndefined();
  if (opts.rawCodes !== false) expect(text.match(RAW_CODE)?.[0], `${what}：错误码或枚举原文`).toBeUndefined();
  expect(w.problems, `${what}：前端或接口错误`).toEqual([]);
}
