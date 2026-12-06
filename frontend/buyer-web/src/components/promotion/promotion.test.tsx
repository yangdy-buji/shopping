import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import CouponCenterPage from "@/app/coupons/page";
import MyCouponsPage from "@/app/account/coupons/page";
import { CouponSection } from "@/components/trade/coupon-section";
import type { ComponentAction, PageComponent } from "@/lib/trade";
import { couponCondition, couponErrorText, couponHeadline, expiryText } from "@/lib/promotion";
import { ClaimableCoupons, MyCoupons, PromotionTags } from "./coupons";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const usd = (amount: string) => ({ amount, currency: "USD" });
const claimable = [
  { templateId: "9", name: "$5 off", type: "AMOUNT_OFF", faceValue: usd("5.00"), threshold: usd("50.00"), validityText: "Valid for 30 days after claiming", claimed: false },
  { templateId: "10", name: "10% off", type: "PERCENT_OFF", percentOff: "10", maxDiscount: usd("20.00"), threshold: usd("0.00"), validityText: "Valid until Dec 31, 2026", claimed: true },
];
const mine = {
  items: [
    { couponId: "3", templateId: "9", name: "$5 off", type: "AMOUNT_OFF", purpose: "MARKETING", faceValue: usd("5.00"), threshold: usd("50.00"), scopeText: "Sitewide", validTo: "2026-12-12T08:00:00Z", status: "AVAILABLE", expiringSoon: true },
    { couponId: "4", templateId: "1", name: "Service credit", type: "AMOUNT_OFF", purpose: "COMPENSATION", faceValue: usd("12.50"), threshold: usd("0.00"), scopeText: "Sitewide", validTo: "2027-12-12T08:00:00Z", status: "LOCKED", expiringSoon: false },
  ],
  total: 2,
  page: 1,
  size: 20,
};

describe("券文案", () => {
  it("券面、门槛、到期与错误码", () => {
    expect(couponHeadline({ type: "AMOUNT_OFF", faceValue: usd("5.00") }, testT("lib.promotion"))).toBe("$5.00 off");
    expect(couponHeadline({ type: "PERCENT_OFF", percentOff: "10", maxDiscount: usd("20.00") }, testT("lib.promotion"))).toBe("10% off (up to $20.00)");
    expect(couponHeadline({ type: "PERCENT_OFF", percentOff: "15" }, testT("lib.promotion"))).toBe("15% off");
    expect(couponHeadline({ type: "SHIPPING_OFF" }, testT("lib.promotion"))).toBe("Free shipping");
    expect(couponHeadline({ type: "SHIPPING_OFF", faceValue: usd("8.00") }, testT("lib.promotion"))).toBe("Up to $8.00 off shipping");
    expect(couponCondition({ threshold: usd("50.00") }, testT("lib.promotion"))).toBe("On orders of $50.00+");
    expect(couponCondition({ threshold: usd("0.00") }, testT("lib.promotion"))).toBe("No minimum");
    expect(couponCondition({}, testT("lib.promotion"))).toBe("No minimum");
    expect(expiryText("2026-12-31T20:00:00Z", testT("lib.promotion"))).toBe("Expires Dec 31, 2026");
    expect(expiryText(undefined, testT("lib.promotion"))).toBe("");
    for (const code of ["PROMO_CLAIM_LIMIT", "PROMO_TEMPLATE_EXHAUSTED", "PROMO_NOT_CLAIMABLE", "PROMO_CODE_CHALLENGE_REQUIRED", "COMMON_UNAUTHENTICATED"]) {
      expect(couponErrorText(code, "x", testT("lib.promotion"))).not.toBe("x");
    }
    expect(couponErrorText("OTHER", "fallback", testT("lib.promotion"))).toBe("fallback");
  });
});

describe("领券", () => {
  it("领券中心：列出可领券，领取后变为 Claimed", async () => {
    serve(
      { path: "/api/buyer/v1/coupons/claimable", body: claimable },
      { method: "POST", path: "/api/buyer/v1/coupons/claim", body: mine.items[0] },
    );
    render(<CouponCenterPage />);
    expect(await screen.findByText("$5.00 off")).toBeTruthy();
    expect(screen.getByText("10% off (up to $20.00)")).toBeTruthy();
    expect(screen.getByRole("button", { name: "10% off claimed" })).toHaveProperty("disabled", true);
    fireEvent.click(screen.getByRole("button", { name: "Claim $5 off" }));
    expect(await screen.findByText("Coupon added to your account.")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ templateId: "9" });
    expect(screen.getByRole("button", { name: "$5 off claimed" })).toBeTruthy();
  });

  it("领取失败显示原因；商品页紧凑模式无券不渲染", async () => {
    serve(
      { path: "/api/buyer/v1/coupons/claimable", body: claimable.slice(0, 1) },
      { method: "POST", path: "/api/buyer/v1/coupons/claim", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } },
    );
    render(<ClaimableCoupons offerId="77" compact />);
    expect(await screen.findByRole("heading", { name: "Coupons" })).toBeTruthy();
    expect(calls[0].path).toContain("offerId=77");
    fireEvent.click(screen.getByRole("button", { name: "Claim $5 off" }));
    expect(await screen.findByText("Please sign in to claim coupons.")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/coupons/claimable", body: [] });
    const { container } = render(<ClaimableCoupons offerId="78" compact />);
    await waitFor(() => expect(calls.length).toBeGreaterThan(2));
    expect(container.textContent).toBe("");
  });

  it("领券中心空与出错", async () => {
    serve({ path: "/api/buyer/v1/coupons/claimable", body: [] });
    render(<ClaimableCoupons />);
    expect(await screen.findByText("No coupons right now")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/coupons/claimable", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<ClaimableCoupons />);
    expect(await screen.findByRole("alert")).toBeTruthy();
  });

  it("活动标签", async () => {
    serve({ path: "/api/buyer/v1/promotions/tags", body: { "77": [{ promotionId: "5", type: "ORDER_THRESHOLD", text: "Save $5 on $50+" }] } });
    render(<PromotionTags offerId="77" />);
    expect(await screen.findByText("Save $5 on $50+")).toBeTruthy();
    // 标签点进活动详情（C4-2c）
    expect(screen.getByRole("link", { name: "Save $5 on $50+" }).getAttribute("href")).toBe("/promotions/5");
    cleanup();
    serve();
    const { container } = render(<PromotionTags offerId="78" />);
    await waitFor(() => expect(calls.length).toBe(2));
    expect(container.textContent).toBe("");
  });
});

describe("我的券", () => {
  it("页签、即将过期、兑换优惠码", async () => {
    serve(
      { path: "/api/buyer/v1/coupons?tab=AVAILABLE", body: mine },
      { path: "/api/buyer/v1/coupons?tab=USED", body: { items: [], total: 0, page: 1, size: 20 } },
      { method: "POST", path: "/api/buyer/v1/coupons/redeem", body: { ...mine.items[0], name: "Holiday" } },
    );
    render(<MyCoupons />);
    expect(await screen.findByText("Expiring soon")).toBeTruthy();
    expect(screen.getByText(/Applied to an order awaiting payment/)).toBeTruthy();
    expect(screen.getByText(/· Service credit$/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Promo code"), { target: { value: " save10 " } });
    fireEvent.click(screen.getByRole("button", { name: "Redeem" }));
    expect(await screen.findByText("Holiday added to your coupons.")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ code: "save10" });
    fireEvent.click(screen.getByRole("tab", { name: "Used" }));
    expect(await screen.findByText("No coupons here")).toBeTruthy();
  });

  it("兑换失败与在其他页签兑换成功切回可用", async () => {
    serve(
      { path: "/api/buyer/v1/coupons?tab=", body: { items: [], total: 0, page: 1, size: 20 } },
      { method: "POST", path: "/api/buyer/v1/coupons/redeem", status: 422, body: { code: "PROMO_CODE_INVALID", message: "This promo code is invalid or has expired." } },
    );
    render(<MyCoupons />);
    await screen.findByText("No coupons here");
    fireEvent.click(screen.getByRole("tab", { name: "Expired" }));
    fireEvent.change(screen.getByLabelText("Promo code"), { target: { value: "BAD" } });
    fireEvent.submit(screen.getByLabelText("Promo code").closest("form")!);
    expect(await screen.findByText("This promo code is invalid or has expired.")).toBeTruthy();
    serve(
      { path: "/api/buyer/v1/coupons?tab=", body: mine },
      { method: "POST", path: "/api/buyer/v1/coupons/redeem", body: mine.items[0] },
    );
    fireEvent.click(screen.getByRole("button", { name: "Redeem" }));
    await waitFor(() => expect(screen.getByRole("tab", { name: "Available" }).getAttribute("aria-selected")).toBe("true"));
  });

  it("加载失败可重试；页面需要登录", async () => {
    serve({ path: "/api/buyer/v1/coupons", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<MyCoupons />);
    expect(await screen.findByRole("button", { name: "Try again" })).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } });
    render(<MyCouponsPage />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/login?next=%2Faccount%2Fcoupons"));
  });
});

describe("结算页选券", () => {
  const component = (mode: string, options: unknown[], actions: ComponentAction[]): PageComponent => ({
    id: "coupon",
    type: "coupon",
    data: { mode, options },
    actions,
  });

  it("改选、取消、不用券与自动选优", async () => {
    const apply = vi.fn(async () => undefined);
    const c = component(
      "AUTO",
      [
        { couponId: "3", name: "$5 off", discount: usd("5.00"), selected: true, usable: true },
        { couponId: "4", name: "$8 off", discount: usd("8.00"), selected: false, usable: true, unusableReason: "Can't be combined with the current promotion; using it replaces that discount." },
        { couponId: "5", name: "$20 off", discount: usd("0.00"), selected: false, usable: false, unusableReason: "Spend $10.00 more to use this coupon." },
      ],
      [
        { type: "SET_COUPON_MODE", fixedParams: {}, enabled: true },
        { type: "REMOVE_COUPON", fixedParams: { couponId: "3" }, enabled: true },
        { type: "APPLY_COUPON", fixedParams: { couponId: "4" }, enabled: true },
        { type: "APPLY_COUPON", fixedParams: { couponId: "5" }, enabled: false },
      ],
    );
    render(<CouponSection component={c} apply={apply} />);
    expect(screen.getByText("Spend $10.00 more to use this coupon.")).toBeTruthy();
    expect(screen.getByRole("checkbox", { name: "$20 off" })).toHaveProperty("disabled", true);
    fireEvent.click(screen.getByRole("checkbox", { name: "$8 off" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "$5 off" }));
    fireEvent.click(screen.getByRole("button", { name: "Don't use coupons" }));
    expect(apply.mock.calls.map((a) => (a as unknown as [{ type: string }[]])[0][0])).toEqual([
      { type: "APPLY_COUPON", couponId: "4" },
      { type: "REMOVE_COUPON", couponId: "3" },
      { type: "SET_COUPON_MODE", mode: "NONE" },
    ]);
    cleanup();
    // 没有券：整张卡不显示
    const none = render(<CouponSection component={component("NONE", [], [{ type: "SET_COUPON_MODE", fixedParams: {}, enabled: true }])} apply={apply} />);
    expect(none.container.innerHTML).toBe("");
    cleanup();
    render(<CouponSection component={component("NONE", [{ couponId: "3", name: "$5 off", discount: usd("5.00"), selected: false, usable: true }], [{ type: "SET_COUPON_MODE", fixedParams: {}, enabled: true }])} apply={apply} />);
    fireEvent.click(screen.getByRole("button", { name: "Use best coupon" }));
    expect(apply).toHaveBeenLastCalledWith([{ type: "SET_COUPON_MODE", mode: "AUTO" }]);
    cleanup();
    const { container } = render(<CouponSection component={undefined} apply={apply} />);
    expect(container.textContent).toBe("");
  });
});
