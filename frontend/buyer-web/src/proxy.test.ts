import { NextRequest } from "next/server";
import { describe, expect, it } from "vitest";
import { buildPaymentCsp, proxy } from "./proxy";

function run(path: string) {
  return proxy(new NextRequest(new URL(path, "https://shop.example.com")));
}

describe("proxy 安全响应头", () => {
  it("支付路由使用带 nonce 的严格 CSP，且每次请求 nonce 不同", () => {
    const a = run("/checkout").headers.get("Content-Security-Policy")!;
    const b = run("/checkout/confirm").headers.get("Content-Security-Policy")!;
    expect(a).toMatch(/script-src 'self' 'nonce-[^']+' 'strict-dynamic' https:\/\/js\.stripe\.com/);
    expect(a).toContain("frame-ancestors 'none'");
    expect(a).not.toEqual(b);
  });

  it("非支付路由只限制被嵌入", () => {
    expect(run("/").headers.get("Content-Security-Policy")).toBe("frame-ancestors 'none'");
    // 前缀相同但不是子路径，不按支付路由处理
    expect(run("/checkouts").headers.get("Content-Security-Policy")).toBe("frame-ancestors 'none'");
  });

  it("全站带 HSTS、nosniff 与 Referrer-Policy", () => {
    const h = run("/products/1").headers;
    expect(h.get("Strict-Transport-Security")).toContain("max-age=31536000");
    expect(h.get("X-Content-Type-Options")).toBe("nosniff");
    expect(h.get("Referrer-Policy")).toBe("strict-origin-when-cross-origin");
  });

  it("个性化页面不缓存，公开页面不加 no-store", () => {
    for (const p of ["/cart", "/account/orders", "/orders/1", "/pay"]) {
      expect(run(p).headers.get("Cache-Control")).toBe("no-store");
    }
    expect(run("/products/1").headers.get("Cache-Control")).toBeNull();
  });

  it("搜索结果不缓存，类目页 CDN 缓存 60 秒", () => {
    expect(run("/search").headers.get("Cache-Control")).toBe("no-store");
    expect(run("/c/kitchen-1").headers.get("Cache-Control")).toBe("public, max-age=0, s-maxage=60");
    expect(run("/c").headers.get("Cache-Control")).toBe("public, max-age=0, s-maxage=60");
    expect(run("/cart").headers.get("Cache-Control")).toBe("no-store");
  });

  it("CSP 违规上报到后端", () => {
    expect(buildPaymentCsp("n")).toContain("report-uri /api/buyer/v1/csp-reports");
  });
});
