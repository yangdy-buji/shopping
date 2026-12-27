import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { AddToCart } from "@/components/product/add-to-cart";
import { cartPage, checkoutPage, orderDetail } from "@/lib/trade.fixture";
import { CartView, reasonText } from "./cart-view";
import { CheckoutView } from "./checkout-view";
import { OrderDetailView, OrdersView, RepayView } from "./orders-view";
import { PaymentResultView } from "./payment-result-view";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

// Stripe.js 与 React 绑定：测试不加载真实脚本
const stripe = {
  createConfirmationToken: vi.fn(async () => ({ confirmationToken: { id: "ctoken_1" } })),
  handleNextAction: vi.fn(async () => ({})),
};
const elements = { submit: vi.fn(async () => ({})) };
vi.mock("@stripe/stripe-js", () => ({ loadStripe: vi.fn(async () => ({})) }));
vi.mock("@stripe/react-stripe-js", () => ({
  Elements: ({ children }: { children: React.ReactNode }) => <div data-testid="stripe-elements">{children}</div>,
  PaymentElement: () => <div data-testid="payment-element" />,
  useStripe: () => stripe,
  useElements: () => elements,
}));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  calls.length = 0;
  Object.values(router).forEach((f) => f.mockReset());
  stripe.createConfirmationToken.mockClear();
  stripe.handleNextAction.mockClear();
  vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "pk_test_123");
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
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
  vi.unstubAllEnvs();
  vi.useRealTimers();
});

const session = { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } };

describe("CartView", () => {
  it("按店铺分组、失效行与合计；勾选、删除、清理失效与留言各发一次操作", async () => {
    serve(session, { path: "/api/buyer/v1/cart", body: cartPage() }, { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) });
    render(<CartView />);
    expect(await screen.findByText("Yuanyuan Store")).toBeTruthy();
    expect(screen.getByText("Air Purifier")).toBeTruthy();
    expect(screen.getByText("Price dropped")).toBeTruthy();
    expect(screen.getByText("Out of stock")).toBeTruthy();
    expect(screen.getByText("Only 10 available.")).toBeTruthy();
    expect(screen.getByTestId("cart-subtotal").textContent).toBe("$258.00");
    // 行小计由后端给出，数量大于 1 才显示（变更 iteration-5 #810）
    expect(screen.getAllByTestId("line-subtotal").map((e) => e.textContent)).toEqual(["Subtotal (2 items): $258.00"]);

    fireEvent.click(screen.getByRole("checkbox", { name: "Select Air Purifier" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    const unselect = calls.find((c) => c.method === "POST")!;
    expect(unselect.body).toMatchObject({ expectVersion: 3, actions: [{ type: "UNSELECT", lineKeys: ["101"] }] });

    fireEvent.click(screen.getByRole("button", { name: "Remove all" }));
    fireEvent.click(screen.getAllByRole("button", { name: "Remove" })[0]);
    fireEvent.click(screen.getByRole("checkbox", { name: "Select all" }));
    fireEvent.click(screen.getByRole("checkbox", { name: /Select all items from/ }));
    const gift = screen.getByLabelText("Gift message");
    fireEvent.change(gift, { target: { value: "Happy birthday" } });
    fireEvent.blur(gift);
    await waitFor(() => expect(calls.filter((c) => c.method === "POST").length).toBe(6));
    const types = calls.filter((c) => c.method === "POST").map((c) => (c.body?.actions as { type: string }[])[0].type);
    expect(types).toEqual(["UNSELECT", "CLEAR_INVALID", "REMOVE", "SELECT_ALL", "SELECT_SHOP", "SET_FIELD"]);
  });

  it("删除一行后可撤销：按原商品与数量重新加购（cn-#86）", async () => {
    serve(
      session,
      { path: "/api/buyer/v1/cart", body: cartPage() },
      { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) },
      { method: "POST", path: "/api/buyer/v1/cart/items", body: cartPage({ version: 5 }) },
    );
    render(<CartView />);
    await screen.findByText("Air Purifier");
    expect(screen.queryByTestId("cart-undo")).toBeNull();
    fireEvent.click(screen.getAllByRole("button", { name: "Remove" })[0]);
    const bar = await screen.findByTestId("cart-undo");
    expect(bar.textContent).toContain("Air Purifier");
    fireEvent.click(screen.getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(calls.some((c) => c.path === "/api/buyer/v1/cart/items")).toBe(true));
    const add = calls.find((c) => c.path === "/api/buyer/v1/cart/items")!;
    expect(add.body).toMatchObject({ quantity: "2" });
    expect(add.body?.offerId).toBeTruthy();
    await waitFor(() => expect(screen.queryByTestId("cart-undo")).toBeNull());
  });

  it("汇总件数按数量合计、改动后刷新页头角标；包邮差额与游客结算提示（验收 2026-12-17）", async () => {
    serve({ path: "/api/buyer/v1/cart", body: cartPage() }, { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) });
    const changed = vi.fn();
    window.addEventListener("vs:cart-changed", changed);
    render(<CartView freeShipping={{ threshold: { amount: "300", currency: "USD" }, standardOnly: true }} />);
    expect(await screen.findByText("Items (2)")).toBeTruthy();
    expect(screen.getByTestId("free-shipping-progress").textContent).toContain("Add $42 more to qualify for free standard shipping");
    expect(await screen.findByTestId("sign-in-to-checkout")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: "Remove" })[0]);
    await waitFor(() => expect(changed).toHaveBeenCalled());
    window.removeEventListener("vs:cart-changed", changed);
    cleanup();
    serve(session, { path: "/api/buyer/v1/cart", body: cartPage() });
    render(<CartView freeShipping={{ threshold: { amount: "75", currency: "USD" }, standardOnly: false }} />);
    expect((await screen.findByTestId("free-shipping-progress")).textContent).toContain("qualifies for free shipping");
    expect(screen.queryByTestId("sign-in-to-checkout")).toBeNull();
  });

  it("凑单提示：有活动 id 时附 “Shop qualifying items” 链接，旧报价没有 id 不带链接（变更 iteration-5 #760）", async () => {
    const page = cartPage();
    const shop = page.components!["shop:1"]!;
    shop.data = {
      ...shop.data,
      promotionHints: [
        { kind: "ORDER_PROMO", text: "Add $6.03 of qualifying items to save $5.00", promotionId: "42" },
        { kind: null, text: "Spend $10 more to save $2", promotionId: null },
      ],
    };
    serve(session, { path: "/api/buyer/v1/cart", body: page });
    render(<CartView />);
    const hints = await screen.findAllByTestId("promo-hint");
    expect(hints).toHaveLength(2);
    expect(hints[0].textContent).toContain("Add $6.03 of qualifying items to save $5.00");
    const link = screen.getByRole("link", { name: "Shop qualifying items" });
    expect(link.getAttribute("href")).toBe("/search?promotion=42");
    expect(hints[1].querySelector("a")).toBeNull();
  });

  it("缺必选属性的行：提示并可在行内补选（变更 iteration-5 #410）", async () => {
    const page = cartPage();
    const line = page.components!["line:101"]!;
    line.data = { ...line.data, unresolvedAttrs: ["plat.packing_slip"], attrOptions: [{ code: "plat.packing_slip", label: "Packing slip", required: true, values: [{ value: "GIFT", label: "Gift" }] }] };
    line.actions = [...(line.actions ?? []), { type: "CHANGE_LINE_ATTRS", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true }];
    serve(session, { path: "/api/buyer/v1/cart", body: page }, { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) });
    render(<CartView />);
    expect(await screen.findByText("Please select options")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Air Purifier Packing slip"), { target: { value: "GIFT" } });
    fireEvent.click(screen.getByRole("button", { name: "Save options" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toMatchObject({ actions: [{ type: "CHANGE_LINE_ATTRS", lineKey: "101", extAttrs: { "plat.packing_slip": "GIFT" } }] });
    // 补选后的响应没有待处理：提示消失
    await waitFor(() => expect(screen.queryByText("Please select options")).toBeNull());
  });

  it("数量连点只发最后一次（防抖 300 毫秒）", async () => {
    serve(session, { path: "/api/buyer/v1/cart", body: cartPage() }, { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) });
    render(<CartView />);
    await screen.findByText("Air Purifier");
    vi.useFakeTimers();
    const plus = screen.getByRole("button", { name: "Increase quantity" });
    fireEvent.click(plus);
    fireEvent.click(plus);
    await act(async () => {
      vi.advanceTimersByTime(350);
    });
    vi.useRealTimers();
    await waitFor(() => expect(calls.filter((c) => c.method === "POST").length).toBe(1));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ actions: [{ type: "CHANGE_QTY", lineKey: "101", quantity: "4" }] });
  });

  it("去结算：已登录创建会话并跳到结算页；未登录跳登录", async () => {
    serve(session, { path: "/api/buyer/v1/cart", body: cartPage() }, { method: "POST", path: "/api/buyer/v1/checkout/sessions", body: checkoutPage() });
    render(<CartView />);
    await screen.findByText("Air Purifier");
    await waitFor(() => expect(calls.some((c) => c.path.includes("auth/session"))).toBe(true));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    fireEvent.click(screen.getByRole("button", { name: "Check out" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout?sid=sid-1"));
    expect(calls.find((c) => c.path.endsWith("/checkout/sessions"))?.body).toEqual({ source: "FROM_CART", cartItemIds: ["101"] });
  });

  it("会话还在查询时不能去结算，不把已登录买家带去登录页（功能验证 #390）", async () => {
    let finish: (r: Response) => void = () => undefined;
    const pending = new Promise<Response>((resolve) => {
      finish = resolve;
    });
    serve({ path: "/api/buyer/v1/cart", body: cartPage() }, { method: "POST", path: "/api/buyer/v1/checkout/sessions", body: { sid: "sid-1" } });
    const base = vi.mocked(fetch).getMockImplementation()!;
    vi.mocked(fetch).mockImplementation(async (url, init) =>
      String(url).includes("auth/session") ? pending : base(url, init),
    );
    render(<CartView />);
    await screen.findByText("Air Purifier");
    const button = screen.getByRole("button", { name: "Check out" }) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    fireEvent.click(button);
    expect(router.push).not.toHaveBeenCalled();
    await act(async () => {
      finish(new Response(JSON.stringify(session.body), { status: 200, headers: { "content-type": "application/json" } }));
    });
    await waitFor(() => expect(button.disabled).toBe(false));
    fireEvent.click(button);
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout?sid=sid-1"));
  });

  it("未登录点去结算跳登录页", async () => {
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } }, { path: "/api/buyer/v1/cart", body: cartPage() });
    render(<CartView />);
    await screen.findByText("Air Purifier");
    // 游客的按钮直接写明要先登录，不让“去结算”点下去才发现是登录页（cn-#84）
    const button = (await screen.findByRole("button", { name: "Sign in to check out" })) as HTMLButtonElement;
    await waitFor(() => expect(button.disabled).toBe(false));
    fireEvent.click(button);
    expect(router.push).toHaveBeenCalledWith("/login?next=%2Fcart%3Fcheckout%3D1");
  });

  it("登录回来（?checkout=1）自动继续结算", async () => {
    window.history.replaceState(null, "", "/cart?checkout=1");
    serve({ path: "/api/buyer/v1/auth/session", body: { userId: "1", email: "a@b.test" } }, { method: "POST", path: "/api/buyer/v1/checkout/sessions", body: { sid: "sid-9" } }, { path: "/api/buyer/v1/cart", body: cartPage() });
    render(<CartView />);
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout?sid=sid-9"));
    expect(router.replace).toHaveBeenCalledWith("/cart");
    window.history.replaceState(null, "", "/");
  });

  it("空购物车与加载失败", async () => {
    serve({ path: "/api/buyer/v1/cart", body: { ...cartPage(), components: {}, hierarchy: { root: "page", children: { page: [] } } } });
    render(<CartView />);
    expect(await screen.findByText("Your cart is empty")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/cart", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<CartView />);
    expect(await screen.findByRole("alert")).toBeTruthy();
  });

  it("操作失败的错误条在下一次操作成功后消失；开始结算时也先清掉（review 2026-12-19）", async () => {
    const cart = { path: "/api/buyer/v1/cart", body: cartPage() };
    serve(session, cart, { method: "POST", path: "/api/buyer/v1/cart/actions", status: 409, body: { code: "TRADE_CART_CONFLICT", message: "Your cart changed. Try again." } });
    render(<CartView />);
    await screen.findByText("Air Purifier");
    fireEvent.click(screen.getByRole("checkbox", { name: "Select Air Purifier" }));
    expect((await screen.findByRole("alert")).textContent).toBe("Your cart changed. Try again.");
    serve(session, cart, { method: "POST", path: "/api/buyer/v1/cart/actions", body: cartPage({ version: 4 }) });
    fireEvent.click(screen.getByRole("checkbox", { name: "Select Air Purifier" }));
    await waitFor(() => expect(screen.queryByRole("alert")).toBeNull());

    // 再失败一次，然后去结算：结算成功跳转，旧错误条不留在页面上
    serve(session, cart, { method: "POST", path: "/api/buyer/v1/cart/actions", status: 409, body: { code: "TRADE_CART_CONFLICT", message: "Your cart changed. Try again." } }, { method: "POST", path: "/api/buyer/v1/checkout/sessions", body: { sid: "sid-1" } });
    fireEvent.click(screen.getByRole("checkbox", { name: "Select Air Purifier" }));
    await screen.findByRole("alert");
    const button = screen.getByRole("button", { name: "Check out" }) as HTMLButtonElement;
    await waitFor(() => expect(button.disabled).toBe(false));
    fireEvent.click(button);
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout?sid=sid-1"));
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("购物车行的图片与标题链接到商品页；没有商品族 id（商品已下线）时不加链接（review 2026-12-19）", async () => {
    const page = cartPage();
    const line = page.components!["line:101"];
    page.components!["line:101"] = { ...line, data: { ...(line.data as object), productId: "9001", familyId: "501" } };
    const gone = page.components!["line:102"];
    page.components!["line:102"] = { ...gone, data: { ...(gone.data as object), productId: "9002", familyId: null } };
    serve(session, { path: "/api/buyer/v1/cart", body: page });
    render(<CartView />);
    const title = (await screen.findByRole("link", { name: "Air Purifier" })) as HTMLAnchorElement;
    expect(title.getAttribute("href")).toBe("/p/item-501?v=9001");
    const row = screen.getByTestId("line-101");
    expect(row.querySelector("img")?.closest("a")?.getAttribute("href")).toBe("/p/item-501?v=9001");
    // 图片链接不重复朗读、不进 Tab 顺序
    expect(row.querySelector("img")?.closest("a")?.getAttribute("aria-hidden")).toBe("true");
    expect(screen.getByText("Old Filter").closest("a")).toBeNull();
  });

  it("失效原因文案", () => {
    expect(reasonText("LIMIT_EXCEEDED", testT("trade.cartView"))).toBe("Purchase limit reached");
    expect(reasonText("GIFT_ONLY", testT("trade.cartView"))).toBe("Available only as a gift");
    expect(reasonText("SALE_MODE_UNSUPPORTED", testT("trade.cartView"))).toBe("Pre-orders aren't supported yet");
    expect(reasonText("OFFER_UNAVAILABLE", testT("trade.cartView"))).toBe("No longer available");
  });
});

describe("CheckoutView", () => {
  const addresses = { path: "/api/buyer/v1/addresses", body: [{ id: "11", address: { receiverName: "Ann", line1: "1 Main St", city: "Austin", region: "TX" } }, { id: "12", address: { receiverName: "Ann", line1: "2 Bay St", city: "SF", region: "CA" } }] };

  it("还没选地址：运费与税显示“填写地址后计算”，合计标为不含运费与税（验收 2026-12-17）", async () => {
    const page = checkoutPage({}, false);
    page.components!["address"]!.data = {};
    serve(session, { path: "/api/buyer/v1/addresses", body: [] }, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    render(<CheckoutView sid="sid-1" />);
    expect((await screen.findAllByText("Calculated after you add an address")).length).toBe(2);
    expect(screen.getByText("Total before shipping & tax")).toBeTruthy();
    expect(screen.queryByText("Order total")).toBeNull();
  });

  it("中国站地址不在配送范围：不显示 0 元运费和预计送达；美国站显示不变（cn-#125）", async () => {
    const text = "该商品无法配送到新疆维吾尔自治区。";
    const page = checkoutPage({ messages: [{ level: "BLOCK", code: "UNDELIVERABLE", text }] }, false);
    for (const c of Object.values(page.components ?? {})) {
      if (c.type === "shipping") c.data = { ...c.data, freight: { amount: "0.00", currency: "USD" }, estimate: { earliest: "2026-12-30", latest: "2026-12-31" } };
    }
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    const { unmount } = render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN" }}>
        <CheckoutView sid="sid-1" />
      </SiteParamsProvider>,
    );
    expect(await screen.findByText("Not deliverable to this address")).toBeTruthy();
    expect(screen.getAllByText(text).length).toBeGreaterThan(0);
    expect(screen.queryByText(/^Arrives/)).toBeNull();
    unmount();

    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    render(<CheckoutView sid="sid-1" />);
    expect((await screen.findAllByText(/^Arrives/)).length).toBeGreaterThan(0);
    expect(screen.queryByText("Not deliverable to this address")).toBeNull();
  });

  it("结算页加载失败给重试：点重试后再次取会话并渲染（review 2026-12-19）", async () => {
    const sessionPath = "/api/buyer/v1/checkout/sessions/sid-1";
    serve(session, addresses, { path: sessionPath, status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(calls.filter((c) => c.method === "GET" && c.path === sessionPath).length).toBe(1);
    serve(session, addresses, { path: sessionPath, body: checkoutPage() });
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText(/Shipment 1 of 2/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Try again" })).toBeNull();
    expect(calls.filter((c) => c.method === "GET" && c.path === sessionPath).length).toBe(2);
  });

  it("分组、运费、税与合计；改配送方式、改地址、优惠码与礼物选项", async () => {
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() }, { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/actions", body: checkoutPage({ version: 3 }) });
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByText(/Shipment 1 of 2/)).toBeTruthy();
    expect(screen.getByText(/Ships from NJ/)).toBeTruthy();
    expect(screen.getByTestId("pay-amount").textContent).toBe("$166.48");
    // 付款按钮带应付金额（iteration-5 #808）
    expect(screen.getByRole("button", { name: "Pay $166.48" })).toBeTruthy();
    const terms = screen.getByTestId("checkout-terms");
    expect(terms.textContent).toContain("By placing your order, you agree to our Terms of Use (including the arbitration agreement)");
    expect([...terms.querySelectorAll("a")].map((x) => x.getAttribute("href"))).toEqual([
      "/policies/terms",
      "/policies/returns",
      "/policies/shipping",
      "/policies/privacy",
      "/policies/notice-at-collection",
    ]);
    expect(screen.getByText("Ships in 2 packages, one payment.")).toBeTruthy();
    expect(screen.getByText("Shipping +$9.00")).toBeTruthy();
    expect(screen.getByTestId("payment-element")).toBeTruthy();

    fireEvent.click(screen.getByRole("radio", { name: "Expedited" }));
    await waitFor(() => expect(calls.filter((c) => c.method === "POST").length).toBe(1));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ expectVersion: 2, actions: [{ type: "SET_SHIPPING", groupKey: "G1", method: "EXPEDITED" }] });

    await screen.findByRole("option", { name: /2 Bay St/ });
    fireEvent.change(screen.getByLabelText("Ship to"), { target: { value: "12" } });
    fireEvent.change(screen.getByRole("textbox", { name: "Promo code" }), { target: { value: "save5" } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));
    fireEvent.click(screen.getByRole("checkbox", { name: /This order is a gift/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === "POST").length).toBe(4));
    const types = calls.filter((c) => c.method === "POST").map((c) => (c.body?.actions as { type: string; addressId?: string; code?: string }[])[0]);
    expect(types[1]).toMatchObject({ type: "SET_ADDRESS", addressId: "12" });
    expect(types[2]).toMatchObject({ type: "APPLY_PROMO_CODE", code: "save5" });
    expect(types[3]).toMatchObject({ type: "SET_FIELD", path: "orderAttrs.plat.gift_order", value: "true" });
  });

  it("包邮凑单提示显示在店铺分组里（CONFIRM 的运费优惠差额，变更 iteration-5 #544）", async () => {
    const page = checkoutPage();
    const groupId = Object.keys(page.components ?? {}).find((k) => page.components![k]!.type === "shopGroup")!;
    const group = page.components![groupId]!;
    group.data = { ...group.data, promotionHints: [{ kind: "SHIPPING_PROMO", text: "Add $12.50 more to get free shipping.", shortfall: { amount: "12.50", currency: "USD" } }] };
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    render(<CheckoutView sid="sid-1" />);
    const hint = await screen.findByTestId("shipping-hint");
    expect(hint.textContent).toContain("Add $12.50 more to get free shipping.");
    // 没有活动 id（缓存的旧报价）：回购物车
    expect(hint.querySelector("a")?.getAttribute("href")).toBe("/cart");
    expect(hint.querySelector("a")?.textContent).toBe("Add items");
  });

  it("包邮凑单提示带活动 id 时直达活动商品（变更 iteration-5 #760）", async () => {
    const page = checkoutPage();
    const groupId = Object.keys(page.components ?? {}).find((k) => page.components![k]!.type === "shopGroup")!;
    const group = page.components![groupId]!;
    group.data = { ...group.data, promotionHints: [{ kind: "SHIPPING_PROMO", text: "Add $12.50 more to get free shipping.", promotionId: "77" }] };
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: page });
    render(<CheckoutView sid="sid-1" />);
    const link = (await screen.findByTestId("shipping-hint")).querySelector("a")!;
    expect(link.getAttribute("href")).toBe("/search?promotion=77");
    expect(link.textContent).toBe("Shop qualifying items");
  });

  it("缺必选属性：阻断提示、不能付款；行内补选后可提交（变更 iteration-5 #410）", async () => {
    const blocked = checkoutPage({ messages: [{ level: "BLOCK", code: "ATTR_REQUIRED", text: "Please select the required options for this item." }] }, false);
    const lineId = Object.keys(blocked.components ?? {}).find((k) => blocked.components![k]!.type === "line")!;
    const line = blocked.components![lineId]!;
    const key = (line.data as { lineKey: string }).lineKey;
    line.data = { ...line.data, title: "Picky Mug", unresolvedAttrs: ["plat.packing_slip"], attrOptions: [{ code: "plat.packing_slip", label: "Packing slip", required: true, values: [{ value: "GIFT", label: "Gift" }] }] };
    line.actions = [...(line.actions ?? []), { type: "CHANGE_LINE_ATTRS", fixedParams: { lineKey: key }, inputParams: {}, enabled: true }];
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: blocked }, { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/actions", body: checkoutPage({ version: 3 }) });
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByText("Please select options")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Picky Mug Packing slip"), { target: { value: "GIFT" } });
    fireEvent.click(screen.getByRole("button", { name: "Save options" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toMatchObject({ actions: [{ type: "CHANGE_LINE_ATTRS", lineKey: key, extAttrs: { "plat.packing_slip": "GIFT" } }] });
    await waitFor(() => expect(screen.queryByText("Please select options")).toBeNull());
  });

  it("版本冲突：用返回的最新组件树重渲染并提示", async () => {
    serve(
      session,
      addresses,
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      {
        method: "POST",
        path: "/api/buyer/v1/checkout/sessions/sid-1/actions",
        status: 409,
        body: { code: "CHECKOUT_VERSION_CONFLICT", message: "updated", details: { latest: checkoutPage({ version: 9 }) } },
      },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("radio", { name: "Expedited" }));
    expect(await screen.findByText("This page has been updated.")).toBeTruthy();
  });

  it("支付：生成确认令牌后提交，3DS 完成后进入结果页", async () => {
    serve(
      session,
      addresses,
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P1", paymentStatus: "REQUIRES_ACTION", nextActionClientSecret: "pi_secret" } },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1"));
    expect(elements.submit).toHaveBeenCalled();
    expect(stripe.handleNextAction).toHaveBeenCalledWith({ clientSecret: "pi_secret" });
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body).toEqual({
      expectVersion: 2,
      submitToken: "tok-1",
      expectedPayAmount: { amount: "166.48", currency: "USD" },
      paymentMethod: { methodType: "CARD", confirmationRef: "ctoken_1" },
    });
  });

  it("价格变化：弹出新明细，确认后再付款", async () => {
    serve(
      session,
      addresses,
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      {
        method: "POST",
        path: "/api/buyer/v1/checkout/sessions/sid-1/submit",
        status: 409,
        body: { code: "TRADE_PRICE_CHANGED", message: "changed", details: { latest: checkoutPage({ version: 2 }) } },
      },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    expect(await screen.findByText("Prices have changed. Please review your order before paying.")).toBeTruthy();
    expect(screen.getByText("Review the new total, then pay again.")).toBeTruthy();
  });

  it("参数被丢弃退回：说明原因、行上显示提示，不说价格变了（变更 iteration-5 #488）", async () => {
    const base = checkoutPage({ version: 2 });
    const lineId = Object.values(base.components ?? {}).find((c) => c.type === "line")?.id ?? "";
    const latest = {
      ...base,
      messages: [
        { level: "INFO", code: "EXT_ATTR_DROPPED", text: "An option you chose for this item is no longer available and was removed.", componentId: lineId },
      ],
    };
    serve(
      session,
      addresses,
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      {
        method: "POST",
        path: "/api/buyer/v1/checkout/sessions/sid-1/submit",
        status: 409,
        body: { code: "TRADE_PRICE_CHANGED", message: "changed", details: { latest, reasons: ["EXT_ATTR_DROPPED"] } },
      },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    expect(await screen.findByText("An option on your order is no longer available. Please review your order before paying.")).toBeTruthy();
    expect(screen.getByText("An option you chose for this item is no longer available and was removed.")).toBeTruthy();
    expect(screen.queryByText("Review the new total, then pay again.")).toBeNull();
  });

  it("阻断：不能提交并说明原因；未配置 Stripe 时显示“支付未配置”", async () => {
    vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "");
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage({}, false) });
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByTestId("payment-unconfigured")).toBeTruthy();
    expect(screen.getByText("Limit 2 per customer.")).toBeTruthy();
    expect(screen.getByRole("button", { name: /^Pay(?:$| \$)/ })).toHaveProperty("disabled", true);
  });

  it("可提交但未配置 Stripe：Pay 禁用，不会生成确认令牌", async () => {
    vi.stubEnv("NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY", "");
    serve(session, addresses, { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage({}, true) });
    render(<CheckoutView sid="sid-1" />);
    expect(await screen.findByTestId("payment-unconfigured")).toBeTruthy();
    const pay = screen.getByRole("button", { name: /^Pay(?:$| \$)/ });
    expect(pay).toHaveProperty("disabled", true);
    fireEvent.click(pay);
    expect(stripe.createConfirmationToken).not.toHaveBeenCalled();
  });

  it("会话过期按来源跳转", async () => {
    serve(session, { path: "/api/buyer/v1/checkout/sessions/sid-1", status: 410, body: { code: "CHECKOUT_SESSION_EXPIRED", message: "expired", details: { source: "BUY_NOW" } } });
    render(<CheckoutView sid="sid-1" />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/"));
  });

  it("再次购买的会话过期回到订单列表", async () => {
    serve(session, { path: "/api/buyer/v1/checkout/sessions/sid-2", status: 410, body: { code: "CHECKOUT_SESSION_EXPIRED", message: "expired", details: { source: "REORDER" } } });
    render(<CheckoutView sid="sid-2" />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/orders"));
  });

  it("新增地址：与地址簿同一校验（采用标准化建议）后设为本次收货地址", async () => {
    const suggested = { receiverName: "Ann", phone: "+17755550100", country: "US", region: "NV", city: "RENO", line1: "3 ELM ST", postalCode: "89501" };
    serve(
      session,
      { path: "/api/buyer/v1/addresses", body: [] },
      { method: "POST", path: "/api/buyer/v1/addresses", body: { id: "13", address: suggested } },
      { method: "POST", path: "/api/buyer/v1/addresses/verify", body: { deliverable: true, skipped: false, suggested, poBox: false, military: false, messages: [] } },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/actions", body: checkoutPage({ version: 3 }) },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: "Add a new address" }));
    fireEvent.change(screen.getByLabelText(/Full name/), { target: { value: "Ann" } });
    fireEvent.change(screen.getByLabelText(/Street address/), { target: { value: "3 Elm St" } });
    fireEvent.change(screen.getByLabelText(/State/), { target: { value: "NV" } });
    fireEvent.change(screen.getByLabelText(/ZIP code/), { target: { value: "89501" } });
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    fireEvent.click(await screen.findByRole("button", { name: /Use 3 ELM ST/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/actions"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/addresses")?.body).toMatchObject({ address: suggested, verified: true, isDefault: false });
    expect(calls.find((c) => c.path.endsWith("/actions"))?.body).toMatchObject({ actions: [{ type: "SET_ADDRESS", addressId: "13" }] });
  });

  it("新增地址：ZIP 与州不一致的字段错误显示在 ZIP 下，不保存", async () => {
    serve(
      session,
      { path: "/api/buyer/v1/addresses", body: [] },
      {
        method: "POST",
        path: "/api/buyer/v1/addresses/verify",
        status: 400,
        body: { code: "COMMON_INVALID_ARGUMENT", message: "Some fields are invalid.", details: { fields: { postalCode: "This ZIP code isn't in CA. Check the ZIP code and state." } } },
      },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: "Add a new address" }));
    fireEvent.change(screen.getByLabelText(/State/), { target: { value: "CA" } });
    fireEvent.change(screen.getByLabelText(/ZIP code/), { target: { value: "10001" } });
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    expect(await screen.findByText("This ZIP code isn't in CA. Check the ZIP code and state.")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.path === "/api/buyer/v1/addresses")).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.getByRole("button", { name: "Add a new address" })).toBeTruthy();
  });

  it("新增地址：校验不可用时保留原输入，保存失败可再试", async () => {
    serve(
      session,
      { path: "/api/buyer/v1/addresses", body: [] },
      { method: "POST", path: "/api/buyer/v1/addresses", status: 409, body: { code: "COMMON_CONFLICT", message: "Please try again." } },
      { method: "POST", path: "/api/buyer/v1/addresses/verify", body: { deliverable: false, skipped: true, poBox: false, military: false, messages: [] } },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: "Add a new address" }));
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    fireEvent.click(await screen.findByRole("button", { name: "Keep as entered" }));
    expect(await screen.findByText("Please try again.")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/addresses")?.body).toMatchObject({ verified: false });
    expect(screen.getByRole("button", { name: "Save address" })).toBeTruthy();
  });
});

describe("PaymentResultView", () => {
  it("处理中轮询直到成功，按发货组展示", async () => {
    const processing = { status: "PROCESSING", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [] };
    const done = { status: "SUCCEEDED", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [orderDetail({ orderNo: "S1" }), orderDetail({ orderNo: "S2" })] };
    let n = 0;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(JSON.stringify(n++ === 0 ? processing : done), { status: 200, headers: { "content-type": "application/json" } })),
    );
    render(<PaymentResultView parent="P1" />);
    expect(await screen.findByText("We're confirming your payment")).toBeTruthy();
    expect(await screen.findByText("Thank you, your order is placed", {}, { timeout: 4000 })).toBeTruthy();
    expect(screen.getByText(/Shipment 2 of 2/)).toBeTruthy();
    expect(screen.getByRole("link", { name: "View order" }).getAttribute("href")).toBe("/orders/S1");
  });

  it("轮询到上限后给“再查一次”：点击后重置计数并再次取数（review 2026-12-19）", async () => {
    const processing = { status: "PROCESSING", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [] };
    const done = { status: "SUCCEEDED", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [orderDetail({ orderNo: "S1" })] };
    let settled = false;
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(settled ? done : processing), { status: 200, headers: { "content-type": "application/json" } }));
    vi.stubGlobal("fetch", fetchMock);
    vi.useFakeTimers();
    render(<PaymentResultView parent="P1" />);
    // 首次取数 + 15 次轮询（每 2 秒一次）
    for (let i = 0; i < 16; i++) {
      await act(async () => {
        await vi.advanceTimersByTimeAsync(2000);
      });
    }
    expect(fetchMock).toHaveBeenCalledTimes(16);
    expect(screen.getByText("This is taking longer than usual. Check your orders in a few minutes.")).toBeTruthy();
    // 到上限后不再自动查
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10000);
    });
    expect(fetchMock).toHaveBeenCalledTimes(16);
    settled = true;
    fireEvent.click(screen.getByRole("button", { name: "Check again" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    // 成功后页面另有问卷等请求，只数支付结果的
    const resultCalls = (fetchMock.mock.calls as unknown as [string][]).filter((c) => String(c[0]).includes("/orders/parents/P1/payment-result"));
    expect(resultCalls.length).toBe(17);
    expect(screen.getByText("Thank you, your order is placed")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Check again" })).toBeNull();
  });

  it("超时前不显示“再查一次”；点击后仍在处理中则继续轮询", async () => {
    const processing = { status: "PROCESSING", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [] };
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(processing), { status: 200, headers: { "content-type": "application/json" } }));
    vi.stubGlobal("fetch", fetchMock);
    vi.useFakeTimers();
    render(<PaymentResultView parent="P1" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(screen.queryByRole("button", { name: "Check again" })).toBeNull();
    for (let i = 0; i < 15; i++) {
      await act(async () => {
        await vi.advanceTimersByTimeAsync(2000);
      });
    }
    fireEvent.click(screen.getByRole("button", { name: "Check again" }));
    for (let i = 0; i < 2; i++) {
      await act(async () => {
        await vi.advanceTimersByTimeAsync(2000);
      });
    }
    // 重新取数 1 次 + 继续轮询 2 次
    expect(fetchMock).toHaveBeenCalledTimes(19);
    expect(screen.queryByRole("button", { name: "Check again" })).toBeNull();
    expect(screen.getByText("This usually takes a few seconds.")).toBeTruthy();
  });

  it("失败可重新支付；已关闭说明原因", async () => {
    serve({ path: "/api/buyer/v1/orders/parents/P1/payment-result", body: { status: "FAILED", parentOrderNo: "P1", payDeadline: "2026-12-18T05:00:00Z", orders: [] } });
    render(<PaymentResultView parent="P1" />);
    expect((await screen.findByRole("link", { name: "Try again" })).getAttribute("href")).toBe("/pay?parent=P1");
    // 拒付后显示付款截止时间（本地时间）与“未扣款”（验收 2026-12-17）
    expect(screen.getByTestId("pay-deadline").textContent).toMatch(/^You haven't been charged\. Pay by .*2026.* to keep this order/);
    cleanup();
    serve({ path: "/api/buyer/v1/orders/parents/P2/payment-result", body: { status: "CLOSED", parentOrderNo: "P2", orders: [] } });
    render(<PaymentResultView parent="P2" />);
    expect(await screen.findByText("This order was canceled")).toBeTruthy();
  });
});

describe("Orders", () => {
  const cards = {
    items: [
      { orderNo: "S1", parentOrderNo: "P1", status: "WAIT_SHIP", statusText: "Ordered", lines: [{ itemId: "1", title: "Air Purifier", quantity: "1" }], payAmount: { amount: "10.00", currency: "USD" }, actions: [], createdAt: "2026-12-18T15:00:00Z" },
      { orderNo: "S2", parentOrderNo: "P1", status: "WAIT_SHIP", statusText: "Ordered", lines: [{ itemId: "2", title: "HEPA Filter", quantity: "1" }], payAmount: { amount: "5.00", currency: "USD" }, actions: [] },
      { orderNo: "S3", parentOrderNo: "P3", status: "WAIT_PAY", statusText: "Payment pending", lines: [], payAmount: { amount: "5.00", currency: "USD" }, actions: [] },
    ],
    total: 3,
    page: 1,
    size: 20,
  };

  it("一次付款展示为一张订单卡片；待付款可去支付；切换页签", async () => {
    serve({ path: "/api/buyer/v1/orders", body: cards });
    render(<OrdersView />);
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    expect(screen.getByText("Air Purifier × 1")).toBeTruthy();
    // 订单卡片显示下单日期（买家验收）
    expect(screen.getByTestId("order-P1").textContent).toMatch(/Placed Dec 18, 2026 · Order P1/);
    expect(screen.getByRole("link", { name: "Pay now" }).getAttribute("href")).toBe("/pay?parent=P3");
    fireEvent.click(screen.getByRole("tab", { name: "Shipped" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("tab=SHIPPED"))).toBe(true));
  });

  it("列表卡片按父单删除：只在可删时显示，成功后重新取第一页；部分保留时提示（cn-#130）", async () => {
    const deletable = {
      ...cards,
      items: [
        { ...cards.items[0], status: "COMPLETED", statusText: "Delivered", actions: [{ code: "DELETE", enabled: true }] },
        { ...cards.items[1], subText: "Cancellation requested" },
        cards.items[2],
      ],
    };
    serve(
      { path: "/api/buyer/v1/orders", body: deletable },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/delete", body: { parentOrderNo: "P1", deletedOrderNos: ["S1"], remainingOrderNos: ["S2"] } },
    );
    render(<OrdersView />);
    expect((await screen.findByTestId("order-P1")).textContent).toContain("Cancellation requested");
    expect(screen.getAllByRole("button", { name: "Delete order" })).toHaveLength(1);
    fireEvent.click(screen.getByRole("button", { name: "Delete order" }));
    calls.length = 0;
    fireEvent.click(screen.getByRole("button", { name: "Yes, delete" }));
    expect(await screen.findByText("Some items are still in progress, so we kept them.")).toBeTruthy();
    await screen.findByTestId("order-P1");
    expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual([
      "POST /api/buyer/v1/orders/parents/P1/delete",
      "GET /api/buyer/v1/orders?tab=ALL&page=1&size=20",
    ]);
  });

  it("页签加载失败后切换页签能恢复；页签内容是 tabpanel", async () => {
    // review 修复：error 从不清空，任一页签失败后切到其他页签仍停在错误页
    serve(
      { path: "/api/buyer/v1/orders?tab=ALL", status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } },
      { path: "/api/buyer/v1/orders?tab=SHIPPED", body: cards },
    );
    render(<OrdersView />);
    expect(await screen.findByText("Boom")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "Shipped" }));
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    expect(screen.queryByText("Boom")).toBeNull();
    expect(screen.getByRole("tabpanel").getAttribute("aria-labelledby")).toBe("orders-tab-SHIPPED");
  });

  it("快速切换页签：旧页签晚到的响应不覆盖当前页签", async () => {
    let releaseAll: (r: Response) => void = () => {};
    vi.stubGlobal(
      "fetch",
      vi.fn((url: string) =>
        String(url).includes("tab=ALL")
          ? new Promise<Response>((resolve) => {
              releaseAll = resolve;
            })
          : Promise.resolve(new Response(JSON.stringify(cards), { status: 200, headers: { "content-type": "application/json" } })),
      ),
    );
    render(<OrdersView />);
    fireEvent.click(screen.getByRole("tab", { name: "Shipped" }));
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    releaseAll(
      new Response(JSON.stringify({ items: [], total: 0, page: 1, size: 20 }), { status: 200, headers: { "content-type": "application/json" } }),
    );
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.getByTestId("order-P1")).toBeTruthy();
    expect(screen.queryByText("No orders yet")).toBeNull();
  });

  it("没有订单", async () => {
    serve({ path: "/api/buyer/v1/orders", body: { items: [], total: 0, page: 1, size: 20 } });
    render(<OrdersView />);
    expect(await screen.findByText("No orders yet")).toBeTruthy();
  });

  it("加载更多：接上下一页，同一父单合成一张卡片；到底后按钮消失；切换页签回到第一页（review H11）", async () => {
    const card = (orderNo: string, parentOrderNo: string) => ({
      orderNo, parentOrderNo, status: "COMPLETED", statusText: "Completed", lines: [], payAmount: { amount: "5.00", currency: "USD" }, actions: [],
    });
    serve(
      // 路由后注册的优先：更具体的第 2 页放最后
      { path: "/api/buyer/v1/orders?tab=SHIPPED", body: { items: [card("S9", "P9")], total: 1, page: 1, size: 20 } },
      { path: "/api/buyer/v1/orders?tab=ALL", body: { items: [card("S1", "P1"), card("S20", "P20")], total: 22, page: 1, size: 20 } },
      { path: "/api/buyer/v1/orders?tab=ALL&page=2", body: { items: [card("S21", "P20"), card("S22", "P22")], total: 22, page: 2, size: 20 } },
    );
    render(<OrdersView />);
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    expect(screen.queryByTestId("order-P22")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Show more orders" }));
    expect(await screen.findByTestId("order-P22")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("tab=ALL&page=2&size=20"))).toBe(true);
    // 第一页的订单还在；被分页切开的父单 P20 只有一张卡片
    expect(screen.getByTestId("order-P1")).toBeTruthy();
    expect(screen.getAllByTestId("order-P20")).toHaveLength(1);
    // 22 条都已加载：没有“加载更多”
    expect(screen.queryByRole("button", { name: "Show more orders" })).toBeNull();
    // 切换页签从第一页重新取
    calls.length = 0;
    fireEvent.click(screen.getByRole("tab", { name: "Shipped" }));
    expect(await screen.findByTestId("order-P9")).toBeTruthy();
    expect(calls.map((c) => c.path).filter((p) => p.includes("/orders?"))).toEqual(["/api/buyer/v1/orders?tab=SHIPPED&page=1&size=20"]);
    expect(screen.queryByTestId("order-P22")).toBeNull();
  });

  it("只有一页时不显示加载更多；加载更多失败保留已加载的订单并提示", async () => {
    serve({ path: "/api/buyer/v1/orders", body: cards });
    const first = render(<OrdersView />);
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Show more orders" })).toBeNull();
    first.unmount();

    serve(
      { path: "/api/buyer/v1/orders", body: { ...cards, total: 45 } },
      { path: "/api/buyer/v1/orders?tab=ALL&page=2", status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } },
    );
    render(<OrdersView />);
    expect(await screen.findByTestId("order-P1")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Show more orders" }));
    expect((await screen.findByRole("alert")).textContent).toBe("Boom");
    expect(screen.getByTestId("order-P1")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Show more orders" })).toBeTruthy();
  });

  it("详情加载失败给重试：点重试后再次取订单并渲染（review 2026-12-19）", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("alert")).toBeTruthy();
    const detail = orderDetail();
    serve({ path: "/api/buyer/v1/orders/S1", body: { ...detail, lines: [{ ...detail.lines![0], extAttrs: { "plat.packing_slip": "GIFT" } }] } });
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("Packing slip: Gift")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Try again" })).toBeNull();
    expect(calls.filter((c) => c.method === "GET" && c.path === "/api/buyer/v1/orders/S1").length).toBe(2);
  });

  it("详情：行上显示买家选的属性（变更 iteration-5 #432）", async () => {
    const detail = orderDetail();
    serve({ path: "/api/buyer/v1/orders/S1", body: { ...detail, lines: [{ ...detail.lines![0], extAttrs: { "plat.packing_slip": "GIFT" } }] } });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText("Packing slip: Gift")).toBeTruthy();
  });

  it("详情：价格明细与支付方式；取消与去支付由后端操作决定", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail() },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 },
    );
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText("Payment pending")).toBeTruthy();
    expect(screen.getByText("Paid with")).toBeTruthy();
    expect(screen.getByText("Visa •••• 4242")).toBeTruthy();
    expect(screen.getByText("State fees")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Pay now" }));
    expect(router.push).toHaveBeenCalledWith("/pay?parent=P1");
    fireEvent.click(screen.getByRole("button", { name: "Cancel order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText("Your order was canceled.")).toBeTruthy();
  });

  it("详情：行显示税前金额，包邮等优惠逐项列出，明细能加出合计（变更 iteration-5 #697 #698）", async () => {
    const usd = (amount: string) => ({ amount, currency: "USD" });
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: orderDetail({
        price: { itemAmount: usd("129.00"), orderPromo: usd("10.00"), coupon: usd("0.00"), freight: usd("5.95"), shippingDiscount: usd("5.95"), tax: usd("9.35"), payAmount: usd("128.35") },
      }),
    });
    render(<OrderDetailView orderNo="S1" />);
    const dl = await screen.findByLabelText("Price details");
    expect(dl.textContent).toContain("Shipping discount−$5.95");
    expect(dl.textContent).toContain("Promotions−$10.00");
    expect(dl.textContent).not.toContain("Coupons");
    expect(screen.queryByText("$138.35")).toBeNull();
    expect(screen.getAllByText("$129.00").length).toBeGreaterThanOrEqual(2);
  });

  it("详情：已退金额、行上已退件数与退款中，金额与进度都来自后端（变更 iteration-5 #742 #743）", async () => {
    const usd = (amount: string) => ({ amount, currency: "USD" });
    const d = orderDetail({ status: "SHIPPED", statusText: "Delivered", subText: "Partially refunded", actions: [] });
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: {
        ...d,
        lines: [{ ...d.lines![0], quantity: "2", refundedQuantity: "1" }],
        refundedAmount: usd("30.87"),
        progress: "REFUND_IN_PROGRESS",
        returningToSender: false,
      },
    });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText("Delivered")).toBeTruthy();
    expect(screen.getByTestId("order-progress").textContent).toBe("Refund in progress");
    expect(screen.queryByText("Partially refunded")).toBeNull();
    expect(screen.getByTestId("line-refunded").textContent).toBe("1 refunded");
    expect(screen.getByTestId("order-refunded").textContent).toBe("Total refunded−$30.87");
  });

  it("详情：零元单取消后行上写 canceled、退货写 returned，不写 refunded（变更 iteration-5 #783）", async () => {
    const usd = (amount: string) => ({ amount, currency: "USD" });
    const d = orderDetail({ status: "CLOSED", statusText: "Canceled", subText: undefined, actions: [] });
    const zero = { ...d, price: { ...d.price, payAmount: usd("0.00") }, refundedAmount: usd("0.00") };
    serve({ path: "/api/buyer/v1/orders/S1", body: { ...zero, lines: [{ ...d.lines![0], refundedQuantity: "1" }] } });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { name: "Canceled" })).toBeTruthy();
    expect(screen.getByTestId("line-refunded").textContent).toBe("1 canceled");
    expect(screen.queryByText("Refunded")).toBeNull();
    cleanup();
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: { ...zero, status: "COMPLETED", statusText: "Delivered", lines: [{ ...d.lines![0], refundedQuantity: "1" }] },
    });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { name: "Delivered" })).toBeTruthy();
    expect(screen.getByTestId("line-refunded").textContent).toBe("1 returned");
  });

  it("详情：承运商退回途中显示 Returning to sender；取消处理中；无退款时不显示已退行（变更 iteration-5 #743 #746）", async () => {
    const d = orderDetail({ status: "SHIPPED", statusText: "Shipped", subText: undefined, actions: [] });
    serve({ path: "/api/buyer/v1/orders/S1", body: { ...d, refundedAmount: { amount: "0.00", currency: "USD" }, returningToSender: true } });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { name: "Returning to sender" })).toBeTruthy();
    expect(screen.queryByTestId("order-refunded")).toBeNull();
    expect(screen.queryByTestId("line-refunded")).toBeNull();
    cleanup();
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", subText: "Cancellation requested", actions: [], progress: "CANCELLATION_IN_PROGRESS" }),
    });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { name: "Ordered" })).toBeTruthy();
    expect(screen.getByTestId("order-progress").textContent).toBe("Cancellation in progress");
  });

  it("取消失败显示原因；订单不存在显示错误", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: orderDetail() },
      { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 409, body: { code: "TRADE_PAYMENT_IN_PROGRESS", message: "A payment for this order is in progress." } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText("A payment for this order is in progress.")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/orders/S9", status: 404, body: { code: "TRADE_ORDER_NOT_FOUND", message: "Order not found." } });
    render(<OrderDetailView orderNo="S9" />);
    expect(await screen.findByText("Order not found.")).toBeTruthy();
  });

  const paid = () =>
    orderDetail({
      status: "WAIT_SHIP",
      statusText: "Ordered",
      actions: [
        { code: "CANCEL_AFTER_PAY", enabled: true },
        { code: "MODIFY_ADDRESS", enabled: true },
      ],
    });
  const addresses = {
    path: "/api/buyer/v1/addresses",
    body: [
      { id: "11", address: { receiverName: "Ann Buyer", line1: "9 Elm St", city: "Portland", region: "OR", postalCode: "97201" } },
      { id: "12", address: { receiverName: "Ann Buyer", line1: "1 PO Box", city: "Austin", region: "TX", postalCode: "73301" } },
    ],
  };

  it("取消先就地确认：点“Keep order”不发请求、回到按钮（变更 iteration-5 #838）", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: paid() }, { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 });
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    expect(screen.getByTestId("confirm-cancel-ask").textContent).toContain("Any payment goes back to your original payment method");
    fireEvent.click(screen.getByRole("button", { name: "Keep order" }));
    expect(screen.queryByTestId("confirm-cancel-ask")).toBeNull();
    expect(screen.getByRole("button", { name: "Cancel order" })).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/cancel"))).toBe(false);
  });

  it("合并下单未付款：取消前说明会取消全部子单，付款说明合并金额（cn-#130）", async () => {
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: orderDetail({
        status: "WAIT_PAY",
        actions: [{ code: "PAY", enabled: true }, { code: "CANCEL", enabled: true }],
        parentOrderCount: 2,
        parentPayAmount: { amount: "30.00", currency: "USD" },
      }),
    });
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    expect(screen.getByTestId("confirm-cancel-ask").textContent).toContain("cancels all 2 orders");
    expect(screen.getByText(/paid at once, \$30\.00 in total/)).toBeTruthy();
  });

  it("详情页删除订单：先确认，成功后显示已删除；没有 DELETE 或不可用时不显示按钮；失败显示后端原因（cn-#130）", async () => {
    const done = (enabled: boolean) => orderDetail({ status: "COMPLETED", statusText: "Delivered", actions: [{ code: "DELETE", enabled }] });
    serve({ path: "/api/buyer/v1/orders/S1", body: done(true) }, { method: "POST", path: "/api/buyer/v1/orders/S1/delete", body: { orderNo: "S1" } });
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Delete order" }));
    fireEvent.click(screen.getByRole("button", { name: "Keep in history" }));
    expect(calls.some((c) => c.path.endsWith("/delete"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "Delete order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, delete" }));
    expect(await screen.findByText("Order deleted.")).toBeTruthy();
    cleanup();
    serve(
      { path: "/api/buyer/v1/orders/S1", body: done(true) },
      { method: "POST", path: "/api/buyer/v1/orders/S1/delete", status: 422, body: { code: "TRADE_ACTION_NOT_ALLOWED", message: "A return is in progress." } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Delete order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, delete" }));
    expect(await screen.findByText("A return is in progress.")).toBeTruthy();
    cleanup();
    serve({ path: "/api/buyer/v1/orders/S1", body: done(false) });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByRole("heading", { name: "Delivered" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Delete order" })).toBeNull();
  });

  it("付款后取消：发起取消请求并提示退款", async () => {
    serve({ path: "/api/buyer/v1/orders/S1", body: paid() }, { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 });
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Cancel order" }));
    fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    expect(await screen.findByText(/received your cancellation request/)).toBeTruthy();
  });

  it("冷静期内取消：刷新后已关闭时提示已取消、退款在途；仍在处理时提示正在取消；零元单不提退款（staging 走查 B13-1）", async () => {
    const future = new Date(Date.now() + 10 * 60_000).toISOString();
    const cooling = (over: Parameters<typeof orderDetail>[0] = {}) =>
      orderDetail({ status: "WAIT_SHIP", statusText: "Ordered", actions: [{ code: "CANCEL_AFTER_PAY", enabled: true, deadline: future }], ...over });
    const closed = (over: Parameters<typeof orderDetail>[0] = {}) =>
      orderDetail({ status: "CLOSED", statusText: "Canceled · Refunded", actions: [], ...over });
    const cancelThenServe = async (before: unknown, after: unknown) => {
      serve({ path: "/api/buyer/v1/orders/S1", body: before });
      render(<OrderDetailView orderNo="S1" />);
      const button = await screen.findByRole("button", { name: "Cancel order" });
      serve({ path: "/api/buyer/v1/orders/S1", body: after }, { method: "POST", path: "/api/buyer/v1/orders/S1/cancel", status: 204 });
      fireEvent.click(button);
      fireEvent.click(screen.getByRole("button", { name: "Yes, cancel it" }));
    };

    await cancelThenServe(cooling(), closed());
    expect(await screen.findByText("Your order was canceled. Your refund is on its way to your original payment method.")).toBeTruthy();
    expect(screen.queryByText(/being canceled/)).toBeNull();
    cleanup();

    await cancelThenServe(cooling(), cooling({ actions: [], progress: "CANCELLATION_IN_PROGRESS" }));
    expect(await screen.findByText("Your order is being canceled. Your refund will go back to your original payment method.")).toBeTruthy();
    cleanup();

    const zero = { price: { ...orderDetail().price!, payAmount: { amount: "0.00", currency: "USD" } } };
    await cancelThenServe(cooling(zero), closed({ ...zero, statusText: "Canceled" }));
    expect(await screen.findByText("Your order was canceled.")).toBeTruthy();
    expect(screen.queryByText(/refund is on its way/)).toBeNull();
  });

  it("确认收货（中国站，C4-1a）：有 CONFIRM_RECEIPT 时显示按钮，确认后用返回的详情刷新并提示；不可用时不显示", async () => {
    const shipped = (actions: { code: string; enabled: boolean }[]) =>
      orderDetail({ status: "SHIPPED", statusText: "Shipped", actions });
    serve(
      { path: "/api/buyer/v1/orders/S1", body: shipped([{ code: "CONFIRM_RECEIPT", enabled: true }]) },
      {
        method: "POST",
        path: "/api/buyer/v1/orders/S1/confirm-receipt",
        body: orderDetail({ status: "COMPLETED", statusText: "Delivered", actions: [] }),
      },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Confirm receipt" }));
    // C4-2c：先问一次再提交
    fireEvent.click(screen.getByRole("button", { name: "Yes, I received it" }));
    expect(await screen.findByText("Thanks! This order is marked as received.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Confirm receipt" })).toBeNull();
    cleanup();

    serve({ path: "/api/buyer/v1/orders/S1", body: shipped([{ code: "CONFIRM_RECEIPT", enabled: false }]) });
    render(<OrderDetailView orderNo="S1" />);
    await screen.findByText("Shipped");
    expect(screen.queryByRole("button", { name: "Confirm receipt" })).toBeNull();
  });

  it("改地址：选择已保存地址 → 试算显示退款与预计送达 → 确认后刷新并提示", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid() },
      addresses,
      {
        path: "/api/buyer/v1/orders/parents/P1/address-change/preview?addressId=11",
        body: { modifiable: true, diffs: [], refundAmount: { amount: "9.78", currency: "USD" }, newLatestDelivery: "2026-12-09", addressVersion: 1, remainingChanges: 2 },
      },
      {
        path: "/api/buyer/v1/orders/parents/P1/address-change/preview?addressId=12",
        body: { modifiable: false, reasonCode: "UNDELIVERABLE", diffs: [], addressVersion: 1, remainingChanges: 2 },
      },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/address-change", body: { changeNo: "AC1", addressVersion: 2, refundAmount: { amount: "9.78", currency: "USD" }, refundNo: "RF1" } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    fireEvent.click(await screen.findByLabelText(/1 PO Box/));
    expect(await screen.findByText("We can't ship this order to that address.")).toBeTruthy();
    expect((screen.getByRole("button", { name: "Use this address" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByLabelText(/9 Elm St/));
    expect(await screen.findByTestId("address-preview")).toBeTruthy();
    expect(screen.getByText("Arrives by Dec 9, 2026")).toBeTruthy();
    expect(screen.getByText("You can change the address 2 times for this order.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Use this address" }));
    expect(await screen.findByText(/refunding \$9.78/)).toBeTruthy();
    const post = calls.find((c) => c.method === "POST" && c.path.endsWith("/address-change"));
    expect(post?.body).toEqual({ addressId: "11", expectedVersion: 1 });
  });

  it("改地址失败显示原因；可取消面板；没有地址时引导新增", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid() },
      addresses,
      {
        path: "/api/buyer/v1/orders/parents/P1/address-change/preview?addressId=11",
        body: { modifiable: true, diffs: [], refundAmount: { amount: "0.00", currency: "USD" }, addressVersion: 1, remainingChanges: 1 },
      },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/address-change", status: 409, body: { code: "TRADE_ADDRESS_VERSION_CONFLICT", message: "The shipping address has changed. Please refresh." } },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    fireEvent.click(await screen.findByLabelText(/9 Elm St/));
    expect(await screen.findByText("Your order total won't change.")).toBeTruthy();
    expect(screen.getByText("You can change the address 1 time for this order.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Use this address" }));
    expect(await screen.findByText("The shipping address has changed. Please refresh.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Keep current address" }));
    expect(screen.queryByRole("region", { name: "Change shipping address" })).toBeNull();
    cleanup();
    serve({ path: "/api/buyer/v1/orders/S1", body: paid() }, { path: "/api/buyer/v1/addresses", body: [] });
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    expect(await screen.findByText(/no saved addresses/)).toBeTruthy();
  });

  it("改地址不可用时原样显示后端原因（次数上限随配置）", async () => {
    serve({
      path: "/api/buyer/v1/orders/S1",
      body: orderDetail({ status: "WAIT_SHIP", actions: [{ code: "MODIFY_ADDRESS", enabled: false, reason: "The shipping address can only be changed 3 times per order." }] }),
    });
    render(<OrderDetailView orderNo="S1" />);
    expect(await screen.findByText("The shipping address can only be changed 3 times per order.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Change address" })).toBeNull();
  });

  it("试算命中次数上限：不写死次数，并刷新订单展示后端原因", async () => {
    // review 修复：LIMIT_REACHED 曾写死 "twice"，与 trade.address-change.max 配置不一致
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid() },
      addresses,
      {
        path: "/api/buyer/v1/orders/parents/P1/address-change/preview?addressId=11",
        body: { modifiable: false, reasonCode: "LIMIT_REACHED", diffs: [], addressVersion: 3, remainingChanges: 0 },
      },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    fireEvent.click(await screen.findByLabelText(/9 Elm St/));
    expect(await screen.findByText("You've reached the maximum number of address changes for this order.")).toBeTruthy();
    expect(screen.queryByText(/twice/)).toBeNull();
    await waitFor(() => expect(calls.filter((c) => c.path === "/api/buyer/v1/orders/S1").length).toBe(2));
  });

  it("连续点选地址：先发后到的试算不覆盖后选的地址", async () => {
    // review 修复：先点 A 再点 B，A 的试算晚到会显示 A 的退款额并决定按钮可用性
    let releaseA: (r: Response) => void = () => {};
    const json = (b: unknown) => new Response(JSON.stringify(b), { status: 200, headers: { "content-type": "application/json" } });
    vi.stubGlobal(
      "fetch",
      vi.fn((url: string) => {
        const u = String(url);
        if (u.startsWith("/api/buyer/v1/orders/S1")) return Promise.resolve(json(paid()));
        if (u.startsWith("/api/buyer/v1/addresses")) return Promise.resolve(json(addresses.body));
        if (u.endsWith("addressId=11"))
          return new Promise<Response>((resolve) => {
            releaseA = resolve;
          });
        return Promise.resolve(json({ modifiable: false, reasonCode: "UNDELIVERABLE", diffs: [], addressVersion: 1, remainingChanges: 1 }));
      }),
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    expect(await screen.findByRole("group", { name: "New shipping address" })).toBeTruthy();
    fireEvent.click(screen.getByLabelText(/9 Elm St/));
    fireEvent.click(screen.getByLabelText(/1 PO Box/));
    expect(await screen.findByText("We can't ship this order to that address.")).toBeTruthy();
    releaseA(json({ modifiable: true, diffs: [], refundAmount: { amount: "9.78", currency: "USD" }, addressVersion: 1, remainingChanges: 1 }));
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByTestId("address-preview")).toBeNull();
    expect((screen.getByRole("button", { name: "Use this address" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("未知原因码按“不可改”兜底", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: paid() },
      addresses,
      {
        path: "/api/buyer/v1/orders/parents/P1/address-change/preview?addressId=11",
        body: { modifiable: false, reasonCode: "SOMETHING_NEW", diffs: [], addressVersion: 1, remainingChanges: 1 },
      },
    );
    render(<OrderDetailView orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Change address" }));
    fireEvent.click(await screen.findByLabelText(/9 Elm St/));
    expect(await screen.findByText("The shipping address can't be changed for this order.")).toBeTruthy();
  });

  it("重新支付：成功后进入结果页；已支付直接跳结果页", async () => {
    serve(
      { path: "/api/buyer/v1/orders/parents/P1/payment-result", body: { status: "FAILED", payAmount: { amount: "12.00", currency: "USD" }, payDeadline: "2026-12-18T05:00:00Z", orders: [] } },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/pay", body: { parentOrderNo: "P1", paymentStatus: "SUCCEEDED" } },
    );
    render(<RepayView parent="P1" />);
    expect((await screen.findByTestId("pay-deadline")).textContent).toContain("Pay by");
    // 付款按钮带金额（买家验收）
    fireEvent.click(await screen.findByRole("button", { name: "Pay $12.00" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1"));
    cleanup();
    serve({ path: "/api/buyer/v1/orders/parents/P2/payment-result", body: { status: "SUCCEEDED", orders: [] } });
    render(<RepayView parent="P2" />);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/checkout/result?parent=P2"));
  });
});

describe("RepayView 已保存的卡", () => {
  it("重新支付默认用默认卡：不生成确认令牌，提交 savedMethodId", async () => {
    serve(
      { path: "/api/buyer/v1/payment-methods", body: [{ id: "77", brand: "visa", last4: "4242", expMonth: 12, expYear: 2030, isDefault: true }] },
      { path: "/api/buyer/v1/orders/parents/P1/payment-result", body: { status: "FAILED", payAmount: { amount: "12.00", currency: "USD" }, orders: [] } },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/pay", body: { parentOrderNo: "P1", paymentStatus: "SUCCEEDED" } },
    );
    stripe.createConfirmationToken.mockClear();
    render(<RepayView parent="P1" />);
    await screen.findByText(/4242/);
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1"));
    expect(stripe.createConfirmationToken).not.toHaveBeenCalled();
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/pay"))?.body).toEqual({
      paymentMethod: { methodType: "CARD", savedMethodId: "77" },
    });
  });
});

describe("AddToCart", () => {
  it("加购成功提示；被调整时显示原因", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/cart/items", body: cartPage() });
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    fireEvent.click(screen.getByRole("button", { name: "Add to cart" }));
    expect(await screen.findByText(/Only 10 available\./)).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ offerId: "7001", quantity: "1" });
  });

  it("立即购买：未登录跳登录页，登录后进入结算", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/checkout/sessions", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "Sign in" } });
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    fireEvent.click(screen.getByRole("button", { name: "Buy now" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/login?next=%2Fp%2Fx-1"));
    serve({ method: "POST", path: "/api/buyer/v1/checkout/sessions", body: checkoutPage() });
    fireEvent.click(screen.getByRole("button", { name: "Buy now" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout?sid=sid-1"));
  });

  it("加购失败显示原因", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/cart/items", status: 422, body: { code: "TRADE_CART_NOT_ALLOWED", message: "This item is out of stock." } });
    render(<AddToCart offerId="7001" returnTo="/p/x-1" />);
    fireEvent.click(screen.getByRole("button", { name: "Add to cart" }));
    expect(await screen.findByText(/This item is out of stock\./)).toBeTruthy();
  });
});

/** review 2026-12-19 U-02：银行验证（3DS）失败的结果不再被丢弃。 */
describe("银行验证（3DS）失败", () => {
  const stripeError = { error: { message: "We are unable to authenticate your payment method." } };

  it("结算页：验证失败仍进结果页，地址带固定标记，不带 Stripe 原始文案", async () => {
    stripe.handleNextAction.mockResolvedValueOnce(stripeError as never);
    serve(
      { path: "/api/buyer/v1/auth/session", body: { userId: "1", displayName: "ann" } },
      { path: "/api/buyer/v1/addresses", body: [] },
      { path: "/api/buyer/v1/checkout/sessions/sid-1", body: checkoutPage() },
      { method: "POST", path: "/api/buyer/v1/checkout/sessions/sid-1/submit", body: { parentOrderNo: "P1", paymentStatus: "REQUIRES_ACTION", nextActionClientSecret: "pi_secret" } },
    );
    render(<CheckoutView sid="sid-1" />);
    await screen.findByText(/Shipment 1 of 2/);
    fireEvent.click(screen.getByRole("button", { name: /^Pay(?:$| \$)/ }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1&action=failed"));
    expect(router.push).toHaveBeenCalledTimes(1);
  });

  it("重新支付页：验证失败带标记进结果页；验证通过不带", async () => {
    const routes: Route[] = [
      { path: "/api/buyer/v1/orders/parents/P1/payment-result", body: { status: "FAILED", payAmount: { amount: "12.00", currency: "USD" }, orders: [] } },
      { method: "POST", path: "/api/buyer/v1/orders/parents/P1/pay", body: { parentOrderNo: "P1", paymentStatus: "REQUIRES_ACTION", nextActionClientSecret: "pi_s2" } },
    ];
    stripe.handleNextAction.mockResolvedValueOnce(stripeError as never);
    serve(...routes);
    render(<RepayView parent="P1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pay $12.00" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1&action=failed"));
    expect(stripe.handleNextAction).toHaveBeenCalledWith({ clientSecret: "pi_s2" });
    cleanup();
    router.push.mockReset();
    serve(...routes);
    render(<RepayView parent="P1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pay $12.00" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/checkout/result?parent=P1"));
  });

  it("结果页：处理中带标记时立即提示并给重新支付入口；不带标记不提示", async () => {
    const processing = { status: "PROCESSING", parentOrderNo: "P1", payAmount: { amount: "10.00", currency: "USD" }, orders: [] };
    serve({ path: "/api/buyer/v1/orders/parents/P1/payment-result", body: processing });
    render(<PaymentResultView parent="P1" actionFailed />);
    const notice = await screen.findByTestId("action-failed");
    expect(notice.getAttribute("role")).toBe("alert");
    expect(notice.textContent).toContain("Bank verification did not go through or was canceled. You can pay again.");
    expect(screen.getByRole("link", { name: "Try again" }).getAttribute("href")).toBe("/pay?parent=P1");
    cleanup();
    render(<PaymentResultView parent="P1" />);
    await screen.findByText("We're confirming your payment");
    expect(screen.queryByTestId("action-failed")).toBeNull();
    expect(screen.queryByRole("link", { name: "Try again" })).toBeNull();
  });

  it("结果页：失败时带标记多一行原因，重新支付入口仍只有一个；已成功不提示", async () => {
    serve({ path: "/api/buyer/v1/orders/parents/P1/payment-result", body: { status: "FAILED", parentOrderNo: "P1", orders: [] } });
    render(<PaymentResultView parent="P1" actionFailed />);
    expect((await screen.findByTestId("action-failed")).textContent).toContain("Bank verification did not go through");
    expect(screen.getAllByRole("link", { name: "Try again" })).toHaveLength(1);
    cleanup();
    serve({ path: "/api/buyer/v1/orders/parents/P2/payment-result", body: { status: "SUCCEEDED", parentOrderNo: "P2", payAmount: { amount: "10.00", currency: "USD" }, orders: [] } });
    render(<PaymentResultView parent="P2" actionFailed />);
    await screen.findByText("Thank you, your order is placed");
    expect(screen.queryByTestId("action-failed")).toBeNull();
  });
});
