/**
 * 浏览器设备判定（中国站支付页 C4-2b，cn-#44）：手机浏览器提交订单 / 重新支付时带 X-Client-Type: h5，支付宝据此走手机网站支付；
 * 电脑浏览器带 web（电脑网站支付、微信扫码）。微信内置浏览器打不开支付宝，另行提示。服务端渲染时没有 navigator，按电脑处理。
 */
type Nav = { userAgent?: string; platform?: string; maxTouchPoints?: number };

function nav(): Nav | undefined {
  return typeof navigator === "undefined" ? undefined : navigator;
}

/** 手机或平板浏览器（含 iPadOS 桌面版 UA：MacIntel 且有多点触控）。 */
export function isMobileBrowser(n: Nav | undefined = nav()): boolean {
  if (!n) return false;
  const ua = n.userAgent ?? "";
  if (/Android|iPhone|iPad|iPod|Mobile|HarmonyOS|OpenHarmony/i.test(ua))
    return true;
  return n.platform === "MacIntel" && (n.maxTouchPoints ?? 0) > 1;
}

/** 微信内置浏览器。 */
export function inWechatBrowser(n: Nav | undefined = nav()): boolean {
  return /MicroMessenger/i.test(n?.userAgent ?? "");
}

/**
 * 这个浏览器里能否走支付宝网页授权登录（cn-#122）：电脑浏览器，或支付宝 App 内置浏览器。手机普通浏览器只能唤起支付宝 App 授权，
 * 授权结果落在 App 里而不是原来的浏览器；微信里打不开支付宝。
 */
export function canUseAlipayLogin(n: Nav | undefined = nav()): boolean {
  if (inWechatBrowser(n)) return false;
  return /AlipayClient/i.test(n?.userAgent ?? "") || !isMobileBrowser(n);
}

/** 微信扫码登录（cn-#129）只在电脑浏览器里显示：手机上没法扫自己屏幕上的码；微信内置浏览器走公众号授权。 */
export function canUseWechatWebLogin(n: Nav | undefined = nav()): boolean {
  return !inWechatBrowser(n) && !isMobileBrowser(n);
}

/** 下单与支付请求带的发起端：手机浏览器 h5，其余 web。 */
export function clientTypeHeader(
  n: Nav | undefined = nav(),
): Record<string, string> {
  return { "X-Client-Type": isMobileBrowser(n) ? "h5" : "web" };
}

/** 小程序的 web-view：微信 7.0.0 起 User-Agent 带 miniProgram（官方 web-view 文档的判断办法）。普通微信浏览器不带。 */
export function inMiniProgramWebView(userAgent: string | null | undefined): boolean {
  return /miniProgram/i.test(userAgent ?? "");
}
