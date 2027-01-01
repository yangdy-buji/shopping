import { NextResponse, type NextRequest } from "next/server";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { MAP_IMAGE_ORIGIN } from "@/lib/store-map";
import {
  ANON_COOKIE,
  ANON_MAX_AGE_SECONDS,
  isTrackablePageRequest,
  trackLanding,
  type AnonCookieAction,
} from "@/lib/attribution";
import { SESSION_COOKIE } from "@/lib/api";
import { decideCategoryRoute, isCategoryPath } from "@/lib/category-route";
import { fetchProductRoute } from "@/lib/product";
import { decideProductRoute, isProductPath } from "@/lib/product-route";
import { CDN_60S_ROUTES, PAYMENT_ROUTES } from "@/lib/routes";

/**
 * 安全响应头（买家端前端架构 §5）：
 * - 全站：HSTS（值与网关一致 max-age=31536000；经网关时网关去掉本头、只在 https 统一下发一条，staging 走查 SEC7-1）、
 *   nosniff、Referrer-Policy、基础 CSP（frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'）、Permissions-Policy（关闭摄像头 / 麦克风 / 定位；
 *   Payment Request 只给本站与 Stripe，Apple Pay / Google Pay 钱包需要；迭代 4 ZAP 基线扫描 10063）
 * - 结算与支付路由：严格 CSP + 每次请求的 nonce，只允许 Stripe、PayPal（PAYPAL_ENVIRONMENT = live / sandbox 时）与人机验证
 *   （Cloudflare Turnstile，只在挑战时加载）的脚本与 iframe（PCI DSS 4.0.1）
 * - 带会话的个性化页面与搜索结果 Cache-Control: no-store；类目页 CDN 60 秒（买家端前端架构 §2）
 * - 商品详情 /p/{familySlug}-{familyId}：301（slug 或变体参数不规范）、410（封禁）、404（不存在）在这里决定（见 lib/product-route）
 * - 类目页 /c/{slug}-{categoryId}：不存在的类目 404 在这里决定（根 loading.tsx 流式输出后页面 notFound() 只能是 200，见 lib/category-route）
 */
const NO_STORE_ROUTES = ["/checkout", "/pay", "/cart", "/account", "/orders", "/login", "/search", "/delay-response", "/pickup"];
export const PERMISSIONS_POLICY = 'camera=(), microphone=(), geolocation=(), payment=(self "https://js.stripe.com")';

/** 中国站结算页放开本站定位：买家点“标上位置”时给收货地址标地图位置（即时配送，cn-#170）；其他页面与美国站仍关闭。 */
export function permissionsPolicy(path: string, locale: string = DEFAULT_LOCALE): string {
  return locale === "zh-CN" && startsWithAny(path, ["/checkout"]) ? PERMISSIONS_POLICY.replace("geolocation=()", "geolocation=(self)") : PERMISSIONS_POLICY;
}

/**
 * 结算与支付页额外放行的图片源（商品图）：运行时环境变量 CSP_IMG_SRC（本机为 MinIO 端口，域名方式为 static.{base}；
 * docs/runbook/domains.md）。只接受空格分隔的 http(s) 源，其他字符一律丢弃，避免注入 CSP 指令。
 */
export function cspImgSources(raw: string | undefined = process.env.CSP_IMG_SRC): string[] {
  return (raw ?? "")
    .split(/\s+/)
    .filter((s) => /^https?:\/\/[A-Za-z0-9.-]+(:\d{1,5})?$/.test(s));
}

/** 人机验证（Cloudflare Turnstile）脚本与 iframe 来源（收银页脚本清单的第三方来源之一，与 Stripe 并列）。 */
export const TURNSTILE_ORIGIN = "https://challenges.cloudflare.com";

/**
 * 人机验证的来源：缺省 Turnstile；中国站运行时环境变量 CHALLENGE_PROVIDER=aliyun 时改放行阿里云验证码（cn-#98）——脚本与图片在
 * alicdn.com，验证请求在 *.captcha-open.aliyuncs.com，设备信息采集在 *.saf.aliyuncs.com 与 cloudauth-device(-dualstack).cn-shanghai.aliyuncs.com；
 * 组件还从 alicdn.com 加载样式表，字体与部分请求用 data: 地址（测试站实测，cn-#154）。
 */
export function challengeCspSources(provider: string | undefined = process.env.CHALLENGE_PROVIDER): {
  script: string;
  frame: string;
  connect: string[];
  img: string[];
  style: string[];
  font: string[];
} {
  if (provider !== "aliyun") return { script: TURNSTILE_ORIGIN, frame: TURNSTILE_ORIGIN, connect: [], img: [], style: [], font: [] };
  const cdn = "https://*.alicdn.com";
  return {
    script: cdn,
    frame: cdn,
    connect: [
      cdn,
      "https://*.captcha-open.aliyuncs.com",
      "https://*.saf.aliyuncs.com",
      "https://cloudauth-device.cn-shanghai.aliyuncs.com",
      "https://cloudauth-device-dualstack.cn-shanghai.aliyuncs.com",
      "data:",
    ],
    img: [cdn, "https://*.captcha-open.aliyuncs.com"],
    style: [cdn],
    font: ["data:"],
  };
}

/**
 * PayPal JS SDK 的来源（迭代 5 切片 5E，收银页脚本清单的第三方来源之一）：运行时环境变量 PAYPAL_ENVIRONMENT。
 * live：www.paypal.com（脚本、按钮 iframe、接口）与 www.paypalobjects.com（图标）；sandbox 另加 www.sandbox.paypal.com（沙箱批准窗口）；
 * mock 或未设置（dev / staging 对接 paypal-mock）：不加载 SDK，模拟批准页在弹窗中打开，不需要任何来源。
 */
export function paypalCspSources(env: string | undefined = process.env.PAYPAL_ENVIRONMENT): { frame: string[]; img: string[] } {
  if (env === "live") return { frame: ["https://www.paypal.com"], img: ["https://www.paypalobjects.com"] };
  if (env === "sandbox") {
    return { frame: ["https://www.paypal.com", "https://www.sandbox.paypal.com"], img: ["https://www.paypalobjects.com"] };
  }
  return { frame: [], img: [] };
}

/**
 * 本站的支付提供方（运行时环境变量 PAYMENT_PROVIDERS，逗号分隔；缺省 stripe,paypal 即美国站）。中国站设 wechatpay,alipay（cn-#29）：
 * 不放行 Stripe 的来源；微信支付 JSAPI 在微信内调起、扫码在本页画码、H5 支付是整页跳转，都不需要额外放行，支付宝随 C3-2 补。
 */
export function paymentProviders(raw: string | undefined = process.env.PAYMENT_PROVIDERS): string[] {
  const list = (raw ?? "")
    .split(",")
    .map((p) => p.trim().toLowerCase())
    .filter((p) => /^[a-z0-9-]+$/.test(p));
  return list.length ? list : ["stripe", "paypal"];
}

export function buildPaymentCsp(
  nonce: string,
  imgSources: string[] = cspImgSources(),
  paypal: { frame: string[]; img: string[] } = paypalCspSources(),
  providers: string[] = paymentProviders(),
  challenge = challengeCspSources(),
): string {
  const pp = paypal.frame.length ? ` ${paypal.frame.join(" ")}` : "";
  const stripe = providers.includes("stripe");
  const stripeScript = stripe ? " https://js.stripe.com" : "";
  const stripeFrame = stripe ? "https://js.stripe.com https://hooks.stripe.com " : "";
  return [
    "default-src 'self'",
    // 人机验证（Turnstile 或阿里云验证码），只在后端要求挑战时才加载（设计变更 iteration-4 #302，收银页脚本清单）
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${stripeScript} ${challenge.script}${pp}`,
    `frame-src ${stripeFrame}${challenge.frame}${pp}`,
    `connect-src 'self'${stripe ? " https://api.stripe.com" : ""}${pp}${challenge.connect.map((o) => ` ${o}`).join("")}`,
    ["img-src 'self' data:", ...(stripe ? ["https://*.stripe.com"] : []), ...paypal.img, ...challenge.img, ...(DEFAULT_LOCALE === "zh-CN" ? [MAP_IMAGE_ORIGIN] : []), ...imgSources].join(" "),
    ["style-src 'self' 'unsafe-inline'", ...challenge.style].join(" "),
    // 没有额外来源时不写，沿用 default-src
    ...(challenge.font.length ? [["font-src 'self'", ...challenge.font].join(" ")] : []),
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "report-uri /api/buyer/v1/csp-reports",
  ].join("; ");
}

/**
 * 非支付页的基础 CSP（review 2026-12-19 S-07）：禁止被嵌入、禁止 <base> 改写相对地址、表单只能提交到本站、禁用插件对象。
 * 不加 script-src：这些页面要加载分析等第三方脚本，脚本白名单只在支付路由执行。站内表单都是同源提交
 * （搜索与筛选是同源 GET，其余由脚本提交）；第三方登录是链接跳转，Apple 登录回调是苹果向本站 POST，不受本页 form-action 约束。
 */
export const BASE_CSP = "frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'";

function startsWithAny(path: string, prefixes: string[]) {
  return prefixes.some((p) => path === p || path.startsWith(p + "/"));
}

/**
 * 来源归因（平台 SPI 计划 K1，见 lib/attribution）：与路由判定并行调用触点接口（≤ 300 毫秒，失败不影响页面），按结果下发或删除 yy_aid。
 */
export function proxy(request: NextRequest): NextResponse | Promise<NextResponse> {
  // 不采集的请求（非页面、结算与支付、预取、机器人等）保持原来的同步路径
  if (!isTrackablePageRequest(request.method, request.nextUrl.pathname, request.headers)) return route(request);
  return trackedProxy(request);
}

async function trackedProxy(request: NextRequest): Promise<NextResponse> {
  const [response, anon] = await Promise.all([
    route(request),
    trackLanding({
      method: request.method,
      url: request.url,
      headers: request.headers,
      cookie: (name) => request.cookies.get(name)?.value,
    }),
  ]);
  return applyAnonCookie(response, anon, request);
}

function route(request: NextRequest): NextResponse | Promise<NextResponse> {
  if (isProductPath(request.nextUrl.pathname)) return productProxy(request);
  if (isCategoryPath(request.nextUrl.pathname)) return categoryProxy(request);
  return withSecurityHeaders(request, undefined);
}

/** 下发 yy_aid 的响应不能被 CDN 缓存（否则所有人拿到同一个 id）：改为 private, no-store。 */
export function applyAnonCookie(response: NextResponse, action: AnonCookieAction, request: NextRequest): NextResponse {
  if (action.type === "set") {
    const secure = request.nextUrl.protocol === "https:" || request.headers.get("x-forwarded-proto") === "https";
    response.cookies.set(ANON_COOKIE, action.anonId, {
      path: "/",
      httpOnly: true,
      sameSite: "lax",
      secure,
      maxAge: ANON_MAX_AGE_SECONDS,
    });
    response.headers.set("Cache-Control", "private, no-store");
  } else if (action.type === "clear") {
    response.cookies.delete(ANON_COOKIE);
    response.headers.set("Cache-Control", "private, no-store");
  }
  return response;
}

/** 类目页：类目不存在时重写到 not-found 并返回 404（UAT E9）。 */
async function categoryProxy(request: NextRequest): Promise<NextResponse> {
  const decision = await decideCategoryRoute(request.nextUrl.pathname);
  return withSecurityHeaders(request, decision.type === "notFound" ? { rewrite: "/category-not-found", status: 404 } : undefined);
}

/** 商品详情：先问后端路由判定（只带买家会话 Cookie，用来判断测试商品能不能看），再放行、301、410 或 404。 */
async function productProxy(request: NextRequest): Promise<NextResponse> {
  const decision = await decideProductRoute(request.nextUrl.pathname, request.nextUrl.searchParams, (id, v) =>
    fetchProductRoute(id, v, request.cookies.get(SESSION_COOKIE)?.value),
  );
  switch (decision.type) {
    case "redirect":
      return applyHeaders(NextResponse.redirect(new URL(decision.location, request.url), 301), request.nextUrl.pathname);
    case "gone":
      return withSecurityHeaders(request, { rewrite: "/product-unavailable", status: 410 });
    case "notFound":
      return withSecurityHeaders(request, { rewrite: "/product-not-found", status: 404 });
    default: {
      const response = withSecurityHeaders(request, undefined);
      if (decision.noStore) response.headers.set("Cache-Control", "private, no-store");
      return response;
    }
  }
}

function withSecurityHeaders(request: NextRequest, rewrite: { rewrite: string; status: number } | undefined) {
  const path = request.nextUrl.pathname;
  const requestHeaders = new Headers(request.headers);
  let csp: string | undefined;

  if (startsWithAny(path, PAYMENT_ROUTES)) {
    const nonce = Buffer.from(crypto.randomUUID()).toString("base64");
    csp = buildPaymentCsp(nonce);
    // Next 读取请求头中的 CSP 自动给框架脚本加 nonce
    requestHeaders.set("x-nonce", nonce);
    requestHeaders.set("Content-Security-Policy", csp);
  }

  const response = rewrite
    ? NextResponse.rewrite(new URL(rewrite.rewrite, request.url), {
        status: rewrite.status,
        request: { headers: requestHeaders },
      })
    : NextResponse.next({ request: { headers: requestHeaders } });
  return applyHeaders(response, path, csp);
}

function applyHeaders(response: NextResponse, path: string, csp?: string) {
  response.headers.set("Strict-Transport-Security", "max-age=31536000");
  response.headers.set("X-Content-Type-Options", "nosniff");
  response.headers.set("Referrer-Policy", "strict-origin-when-cross-origin");
  response.headers.set("Permissions-Policy", permissionsPolicy(path));
  response.headers.set("Content-Security-Policy", csp ?? BASE_CSP);
  if (startsWithAny(path, NO_STORE_ROUTES)) {
    response.headers.set("Cache-Control", "no-store");
  } else if (startsWithAny(path, CDN_60S_ROUTES)) {
    response.headers.set("Cache-Control", "public, max-age=0, s-maxage=60");
  }
  return response;
}

export const config = {
  matcher: ["/((?!_next/static|_next/image|favicon.ico|icon.svg|apple-icon.png|robots.txt|sitemap|feeds/).*)"],
};
