import { NextRequest, type NextResponse } from "next/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import { resetCategoryCache } from "./lib/category-route";
import { buildPaymentCsp, challengeCspSources, cspImgSources, paymentProviders, permissionsPolicy, proxy } from "./proxy";

function run(path: string) {
  return proxy(new NextRequest(new URL(path, "https://shop.example.com"))) as NextResponse;
}

function runAsync(path: string) {
  return Promise.resolve(proxy(new NextRequest(new URL(path, "https://shop.example.com"))));
}

function backend(status: number, body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue(
    new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }),
  );
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

const route = {
  familyId: "9007199254740993",
  familySlug: "coolio-breeze",
  productId: "9007199254740995",
  status: "ACTIVE",
  requestedMatched: true,
  canonicalUrl: "/p/coolio-breeze-9007199254740993",
  url: "/p/coolio-breeze-9007199254740993?v=9007199254740995",
};

describe("proxy 商品详情状态码", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("规范地址放行，带安全头；后端调用不带 Cookie", async () => {
    const f = backend(200, route);
    const res = await runAsync("/p/coolio-breeze-9007199254740993?v=9007199254740995");
    expect(res.status).toBe(200);
    expect(res.headers.get("x-middleware-next")).toBe("1");
    expect(res.headers.get("X-Content-Type-Options")).toBe("nosniff");
    const [url, init] = f.mock.calls[0];
    expect(String(url)).toContain("/api/buyer/v1/product-families/9007199254740993/route?v=9007199254740995");
    expect(init.credentials).toBe("omit");
    expect(new Headers(init.headers).get("cookie")).toBeNull();
  });

  it("登录买家只转发会话 Cookie；测试商品的页面不进公共缓存（变更 iteration-5 #1056）", async () => {
    const f = backend(200, { ...route, testProduct: true });
    const req = new NextRequest(new URL("/p/coolio-breeze-9007199254740993", "https://shop.example.com"), {
      headers: { cookie: "SHOP_SID=abc-123; SHOP_CART=zzz" },
    });
    const res = await Promise.resolve(proxy(req));
    expect(new Headers(f.mock.calls[0][1].headers).get("cookie")).toBe("SHOP_SID=abc-123");
    expect(res.headers.get("Cache-Control")).toBe("private, no-store");
  });

  it("slug 不一致 301 到当前 slug 并保留 v", async () => {
    backend(200, route);
    const res = await runAsync("/p/old-name-9007199254740993?v=9007199254740995&utm_source=x");
    expect(res.status).toBe(301);
    expect(res.headers.get("location")).toBe(
      "https://shop.example.com/p/coolio-breeze-9007199254740993?utm_source=x&v=9007199254740995",
    );
  });

  it("封禁 410、不存在 404（重写到对应页面）", async () => {
    backend(200, { ...route, status: "BLOCKED" });
    const gone = await runAsync("/p/coolio-breeze-9007199254740993");
    expect(gone.status).toBe(410);
    expect(gone.headers.get("x-middleware-rewrite")).toContain("/product-unavailable");

    backend(404, { code: "PRODUCT_FAMILY_NOT_FOUND", message: "Product family not found." });
    const missing = await runAsync("/p/coolio-breeze-1");
    expect(missing.status).toBe(404);
    expect(missing.headers.get("x-middleware-rewrite")).toContain("/product-not-found");
  });
});

describe("proxy 类目页状态码（UAT E9）", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    resetCategoryCache();
  });
  const tree = [{ id: "1", name: "Kitchen", slug: "kitchen", children: [{ id: "12", name: "Mugs", slug: "mugs" }] }];

  it("存在的类目（含子类目）放行", async () => {
    const f = backend(200, tree);
    const res = await runAsync("/c/mugs-12");
    expect(res.status).toBe(200);
    expect(res.headers.get("x-middleware-next")).toBe("1");
    expect(String(f.mock.calls[0][0])).toContain("/api/buyer/v1/catalog/categories");
    expect(new Headers(f.mock.calls[0][1].headers).get("cookie")).toBeNull();
  });

  it("不存在的类目与不合法的段 404（重写到 not-found）", async () => {
    backend(200, tree);
    const missing = await runAsync("/c/nothing-999");
    expect(missing.status).toBe(404);
    expect(missing.headers.get("x-middleware-rewrite")).toContain("/category-not-found");
    expect(missing.headers.get("X-Content-Type-Options")).toBe("nosniff");
    expect((await runAsync("/c/no-id")).status).toBe(404);
  });

  it("后端不可用时放行，由页面降级", async () => {
    backend(503, { code: "COMMON_UNAVAILABLE", message: "down" });
    const res = await runAsync("/c/kitchen-1");
    expect(res.status).toBe(200);
    expect(res.headers.get("x-middleware-rewrite")).toBeNull();
  });
});

describe("proxy 安全响应头", () => {
  it("支付路由使用带 nonce 的严格 CSP，且每次请求 nonce 不同", () => {
    const a = run("/checkout").headers.get("Content-Security-Policy")!;
    const b = run("/checkout/confirm").headers.get("Content-Security-Policy")!;
    expect(a).toMatch(/script-src 'self' 'nonce-[^']+' 'strict-dynamic' https:\/\/js\.stripe\.com/);
    // 人机验证（Turnstile）只增加这一个来源，脚本与 iframe 都限定到 challenges.cloudflare.com（设计变更 iteration-4 #302）
    expect(a).toMatch(/script-src [^;]*https:\/\/challenges\.cloudflare\.com/);
    expect(a).toMatch(/frame-src [^;]*https:\/\/challenges\.cloudflare\.com/);
    expect(a).not.toMatch(/script-src [^;]*\*/);
    expect(a).toContain("frame-ancestors 'none'");
    expect(a).not.toEqual(b);
  });

  it("非支付路由下发基础 CSP：禁止被嵌入、限制 base 与表单提交目标、禁用插件对象，不限制脚本来源", () => {
    const base = "frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'";
    expect(run("/").headers.get("Content-Security-Policy")).toBe(base);
    // 前缀相同但不是子路径，不按支付路由处理
    expect(run("/checkouts").headers.get("Content-Security-Policy")).toBe(base);
    expect(run("/search").headers.get("Content-Security-Policy")).not.toContain("script-src");
  });

  it("支付路由的严格策略不受基础 CSP 影响", () => {
    for (const path of ["/checkout", "/pay"]) {
      const csp = run(path).headers.get("Content-Security-Policy")!;
      expect(csp).toMatch(/^default-src 'self'; script-src 'self' 'nonce-[^']+' 'strict-dynamic'/);
      expect(csp).toContain("frame-ancestors 'none'; base-uri 'self'; form-action 'self'; report-uri /api/buyer/v1/csp-reports");
      // 支付页靠 default-src 'self' 兜住 object，不另加 object-src
      expect(csp).not.toContain("object-src");
    }
  });

  it("全站带 HSTS、nosniff 与 Referrer-Policy", () => {
    const h = run("/products/1").headers;
    expect(h.get("Strict-Transport-Security")).toBe("max-age=31536000");
    expect(h.get("X-Content-Type-Options")).toBe("nosniff");
    expect(h.get("Referrer-Policy")).toBe("strict-origin-when-cross-origin");
    expect(h.get("Permissions-Policy")).toContain("camera=()");
    expect(h.get("Permissions-Policy")).toContain('payment=(self "https://js.stripe.com")');
  });

  it("只有中国站结算页放开本站定位（即时配送标地址，cn-#170）", () => {
    expect(permissionsPolicy("/checkout/abc", "zh-CN")).toContain("geolocation=(self)");
    expect(permissionsPolicy("/", "zh-CN")).toContain("geolocation=()");
    expect(permissionsPolicy("/checkout/abc", "en-US")).toContain("geolocation=()");
  });

  it("个性化页面不缓存，公开页面不加 no-store", () => {
    for (const p of ["/cart", "/account/orders", "/orders/1", "/pay", "/pickup/abc"]) {
      expect(run(p).headers.get("Cache-Control")).toBe("no-store");
    }
    expect(run("/products/1").headers.get("Cache-Control")).toBeNull();
  });

  it("搜索结果不缓存，类目页 CDN 缓存 60 秒", async () => {
    resetCategoryCache();
    backend(200, [{ id: "1", name: "Kitchen", slug: "kitchen" }]);
    expect(run("/search").headers.get("Cache-Control")).toBe("no-store");
    expect((await runAsync("/c/kitchen-1")).headers.get("Cache-Control")).toBe("public, max-age=0, s-maxage=60");
    vi.unstubAllGlobals();
    expect(run("/c").headers.get("Cache-Control")).toBe("public, max-age=0, s-maxage=60");
    expect(run("/cart").headers.get("Cache-Control")).toBe("no-store");
  });

  it("CSP 违规上报到后端", () => {
    expect(buildPaymentCsp("n")).toContain("report-uri /api/buyer/v1/csp-reports");
  });

  it("支付页 img-src 追加运行时配置的商品图源，非法值丢弃", () => {
    expect(cspImgSources("https://static.vsmall.cc  http://localhost:9100")).toEqual([
      "https://static.vsmall.cc",
      "http://localhost:9100",
    ]);
    expect(cspImgSources("https://a.example.com; script-src *  javascript:alert(1) https://b.example.com/path")).toEqual([]);
    expect(cspImgSources(undefined)).toEqual([]);
    expect(buildPaymentCsp("n", ["https://static.vsmall.cc"])).toContain(
      "img-src 'self' data: https://*.stripe.com https://static.vsmall.cc;",
    );
    expect(buildPaymentCsp("n", [])).toContain("img-src 'self' data: https://*.stripe.com;");
  });

  it("支付页 CSP 默认读取环境变量 CSP_IMG_SRC", () => {
    const prev = process.env.CSP_IMG_SRC;
    process.env.CSP_IMG_SRC = "https://static.example.com";
    try {
      expect(run("/checkout").headers.get("Content-Security-Policy")).toContain("https://static.example.com");
    } finally {
      if (prev === undefined) delete process.env.CSP_IMG_SRC;
      else process.env.CSP_IMG_SRC = prev;
    }
  });
});

describe("支付提供方决定 CSP 的 Stripe 来源（中国站 cn-#29）", () => {
  it("缺省是美国站的 stripe,paypal，CSP 与之前一致", () => {
    expect(paymentProviders(undefined)).toEqual(["stripe", "paypal"]);
    expect(buildPaymentCsp("n", [])).toContain("script-src 'self' 'nonce-n' 'strict-dynamic' https://js.stripe.com");
    expect(buildPaymentCsp("n", [])).toContain("img-src 'self' data: https://*.stripe.com;");
  });
  it("中国站不放行 Stripe", () => {
    const aliyun = buildPaymentCsp("n", [], { frame: [], img: [] }, paymentProviders("wechatpay, alipay"), challengeCspSources("aliyun"));
    expect(aliyun).not.toContain("cloudflare");
    expect(aliyun).toContain("connect-src 'self' https://*.alicdn.com https://*.captcha-open.aliyuncs.com");
    expect(aliyun).toContain("https://cloudauth-device-dualstack.cn-shanghai.aliyuncs.com data:;");
    expect(aliyun).toContain("style-src 'self' 'unsafe-inline' https://*.alicdn.com;");
    expect(aliyun).toContain("font-src 'self' data:;");
    const csp = buildPaymentCsp("n", [], { frame: [], img: [] }, paymentProviders("wechatpay, alipay"));
    expect(csp).not.toContain("stripe");
    expect(csp).toContain("connect-src 'self';");
    expect(csp).toContain("style-src 'self' 'unsafe-inline';");
    expect(csp).not.toContain("font-src");
    expect(csp).toContain("img-src 'self' data:;");
  });
});
