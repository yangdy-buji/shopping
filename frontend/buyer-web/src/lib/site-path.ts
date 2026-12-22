/**
 * 站内路径白名单（防开放跳转）：登录后 next、站内信链接、帮助 / 政策页链接、搜索词干预跳转共用。
 * 普通模块（不带 "use client"），服务端组件与客户端组件都能用。
 *
 * <p>只看 startsWith("/") 不够：浏览器按 WHATWG 解析 URL 时会先去掉 tab、换行、回车，"/\t/evil.com" 被当成 "//evil.com"（协议相对，跳到外站）；
 * 反斜杠在特殊协议里等同 "/"。所以：拒绝控制字符与反斜杠，再按固定的假来源解析，要求同源，返回规范化后的 pathname + search + hash，
 * 并再查一次规范化结果不是 "//" 开头（"/.//evil.com" 的 pathname 是 "//evil.com"）。
 *
 * @return 安全的站内路径；不合格返回 undefined，由调用方决定回落值
 */
const BASE = "https://site.invalid";
const UNSAFE = /[\u0000-\u001f\u007f\\]/;

export function sitePath(input: string | null | undefined): string | undefined {
  if (!input || !input.startsWith("/") || input.startsWith("//") || UNSAFE.test(input)) return undefined;
  let url: URL;
  try {
    url = new URL(input, BASE);
  } catch {
    return undefined;
  }
  if (url.origin !== BASE) return undefined;
  const out = url.pathname + url.search + url.hash;
  return out.startsWith("/") && !out.startsWith("//") ? out : undefined;
}
