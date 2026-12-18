import { act, cleanup, render, renderHook, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { cartPage, checkoutPage } from "@/lib/trade.fixture";
import { children, data, findAction, groupByParent, messagesFor, toAction } from "@/lib/trade";
import { publishableKey, stripePromise, toMinorUnits } from "@/lib/stripe";
import { usePage } from "@/lib/use-page";
import CartPage, { generateMetadata as cartMeta } from "./cart/page";
import CheckoutPage from "./checkout/page";
import PaymentResultPage from "./checkout/result/page";
import OrderDetailPage from "./orders/[orderNo]/page";
import OrdersPage, { generateMetadata as ordersMeta } from "./orders/page";
import PayPage from "./pay/page";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
// 购物车页服务端读全店包邮门槛：本测试的 fetch 永不返回，这里直接给“没有包邮活动”
vi.mock("@/lib/site", async (orig) => ({ ...(await orig<typeof import("@/lib/site")>()), getStoreFreeShipping: async () => null }));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("交易路由页面", () => {
  it("不被收录；需要登录的页面先显示骨架屏", async () => {
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
    expect((await cartMeta()).robots).toEqual({ index: false });
    expect((await ordersMeta()).robots).toEqual({ index: false });
    render(await CartPage());
    expect(screen.getByRole("heading", { name: "Cart" })).toBeTruthy();
    render(await CheckoutPage({ searchParams: Promise.resolve({ sid: "s1" }) }));
    render(<OrdersPage />);
    render(await OrderDetailPage({ params: Promise.resolve({ orderNo: "S1" }) }));
    render(await PaymentResultPage({ searchParams: Promise.resolve({ parent: "P1" }) }));
    render(await PayPage({ searchParams: Promise.resolve({ parent: "P1" }) }));
    expect(screen.getAllByRole("status", { name: "Loading" }).length).toBeGreaterThan(3);
  });

  it("缺少参数时给出返回入口", async () => {
    render(await PaymentResultPage({ searchParams: Promise.resolve({}) }));
    render(await PayPage({ searchParams: Promise.resolve({}) }));
    expect(screen.getAllByRole("link", { name: "Your orders" })).toHaveLength(2);
  });
});

describe("lib/trade", () => {
  it("层级、操作、消息与数据取值", () => {
    const page = checkoutPage();
    expect(children(page, "group:G1").map((c) => c.id)).toEqual(["line:L1", "shipping:G1", "note:G1"]);
    expect(children(page, "missing")).toEqual([]);
    const shipping = page.components?.["shipping:G1"];
    expect(toAction(findAction(shipping, "SET_SHIPPING")!, { method: "EXPEDITED" })).toEqual({ type: "SET_SHIPPING", groupKey: "G1", method: "EXPEDITED" });
    expect(findAction(undefined, "X")).toBeUndefined();
    expect(data<{ method: string }>(shipping).method).toBe("STANDARD");
    expect(data(undefined)).toEqual({});
    expect(messagesFor(cartPage(), "line:101")).toHaveLength(1);
    expect(messagesFor(cartPage(), null)).toHaveLength(0);
  });

  it("订单卡片按父单分组，状态取进度最靠前的未关闭子单", () => {
    const groups = groupByParent([
      { orderNo: "S1", parentOrderNo: "P1", status: "SHIPPED" },
      { orderNo: "S2", parentOrderNo: "P1", status: "WAIT_SHIP" },
      { orderNo: "S3", parentOrderNo: "P2", status: "CLOSED" },
    ]);
    expect(groups).toEqual([
      expect.objectContaining({ parentOrderNo: "P1", status: "WAIT_SHIP" }),
      expect.objectContaining({ parentOrderNo: "P2", status: "CLOSED" }),
    ]);
  });

  it("金额转最小货币单位；未配置可发布密钥不加载 Stripe", () => {
    expect(toMinorUnits("12.34")).toBe(1234);
    expect(toMinorUnits("5")).toBe(500);
    expect(toMinorUnits("0.5")).toBe(50);
    expect(toMinorUnits("-1.20")).toBe(-120);
    vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "");
    expect(publishableKey()).toBe("");
    expect(stripePromise()).toBeNull();
    vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_1");
    expect(stripePromise()).not.toBeNull();
  });

  it("usePage 请求串行排队，最终采用最新序号的结果", async () => {
    const { result } = renderHook(() => usePage());
    let resolveFirst: (v: ReturnType<typeof cartPage>) => void = () => {};
    const first = new Promise<ReturnType<typeof cartPage>>((r) => (resolveFirst = r));
    await act(async () => {
      const p1 = result.current.run(() => first);
      const p2 = result.current.run(async () => cartPage({ version: 5 }));
      resolveFirst(cartPage({ version: 4 }));
      await Promise.all([p1, p2]);
    });
    expect(result.current.page?.version).toBe(5);
  });

  it("usePage 排队的请求在发出时取最新版本号，不用点击那一刻的（变更 iteration-5 #838）", async () => {
    const { result } = renderHook(() => usePage());
    const versions: number[] = [];
    await act(async () => {
      result.current.setPage(cartPage({ version: 4 }));
      const p1 = result.current.run(async (_seq, version) => {
        versions.push(version);
        return cartPage({ version: 5 });
      });
      const p2 = result.current.run(async (_seq, version) => {
        versions.push(version);
        return cartPage({ version: 6 });
      });
      await Promise.all([p1, p2]);
    });
    expect(versions).toEqual([4, 5]);
    expect(result.current.page?.version).toBe(6);
  });
});
