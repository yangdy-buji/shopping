import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { offerFixture, pageFixture } from "@/lib/product.fixture";
import { BuyBox } from "./buy-box";
import { PriceBlock } from "./price-block";
import { ProductDetail } from "./product-detail";
import { ProductGallery } from "./product-gallery";
import { ProductUnavailable } from "./product-unavailable";
import { VariantSelector } from "./variant-selector";
import { variantGroups } from "@/lib/product";
import { lineAttrText } from "@/lib/trade";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));

afterEach(cleanup);

describe("PriceBlock", () => {
  it("价内含税站点写“价格已含税”，美国站仍写不含税（C5-2b）", () => {
    const { rerender } = render(<PriceBlock offer={offerFixture()} />);
    expect(screen.getByText("Price shown before tax.")).toBeTruthy();
    rerender(<PriceBlock offer={offerFixture()} taxInclusive />);
    expect(screen.getByText("Price includes tax.")).toBeTruthy();
    expect(screen.queryByText("Price shown before tax.")).toBeNull();
  });

  it("限时价：现价、MSRP 划线与截止时间", () => {
    render(<PriceBlock offer={offerFixture()} />);
    expect(screen.getByTestId("unit-price").textContent).toBe("Price: $179.00");
    expect(screen.getByTestId("strike-price").textContent).toBe("MSRP: $229.99");
    expect(screen.getByText("Limited-time deal")).toBeTruthy();
    expect(screen.getByTestId("sale-ends").textContent).toBe("Deal ends Nov 20, 12:00 AM PST");
  });

  it("标准价 + Was 划线；无划线时不显示", () => {
    const base = offerFixture().price!;
    const { rerender } = render(
      <PriceBlock offer={offerFixture({ price: { ...base, source: "LIST", strikeType: "WAS_PRICE", saleEndsAt: undefined } })} />,
    );
    expect(screen.getByTestId("strike-price").textContent).toBe("Was: $229.99");
    expect(screen.queryByText("Limited-time deal")).toBeNull();
    rerender(
      <PriceBlock
        offer={offerFixture({ price: { ...base, source: "LIST", strikeType: "NONE", strikePrice: undefined, saleEndsAt: undefined } })}
      />,
    );
    expect(screen.queryByTestId("strike-price")).toBeNull();
  });

  it("隐藏价格不展示金额；无价格与无 offer", () => {
    const { rerender, container } = render(<PriceBlock offer={offerFixture({ priceHidden: true, price: undefined })} />);
    expect(screen.getByText("See price in cart")).toBeTruthy();
    expect(container.textContent).not.toContain("$");
    rerender(<PriceBlock offer={offerFixture({ price: undefined })} />);
    expect(screen.getByText("Price not available")).toBeTruthy();
    rerender(<PriceBlock offer={undefined} />);
    expect(container.textContent).toBe("");
  });
});

describe("VariantSelector", () => {
  it("当前项不是链接，其他取值是 ?v= 链接，无在售的标注 unavailable", () => {
    render(<VariantSelector groups={variantGroups(pageFixture())} />);
    const color = screen.getByRole("group", { name: "Color: Black" });
    expect(within(color).getByText("Black").getAttribute("aria-current")).toBe("true");
    const white = within(color).getByRole("link", { name: "White (unavailable)" });
    expect(white.getAttribute("href")).toBe("/p/coolio-breeze-9007199254740993?v=9007199254740996");
    const size = screen.getByRole("group", { name: "Size: Large" });
    expect(within(size).getByRole("link", { name: "Small" })).toBeTruthy();
  });

  it("在售但缺货（与加购同一判定）的规格标注 out of stock，仍可点击（UAT E26）", () => {
    const base = pageFixture();
    const siblings = (base.siblings ?? []).map((s) => (s.productId === "9007199254740998" ? { ...s, sellable: false } : s));
    render(<VariantSelector groups={variantGroups({ ...base, siblings })} />);
    const size = screen.getByRole("group", { name: "Size: Large" });
    const small = within(size).getByRole("link", { name: "Small (out of stock)" });
    expect(small.className).toContain("line-through");
    expect(within(size).getByText("Large").className).not.toContain("line-through");
  });

  it("无维度不渲染", () => {
    const { container } = render(<VariantSelector groups={[]} />);
    expect(container.innerHTML).toBe("");
  });
});

describe("BuyBox", () => {
  it("买家可选属性：必选没选不能加购，选了随请求带上", async () => {
    const fetchMock = vi.fn(async (url: string) =>
      new Response(JSON.stringify(String(url).endsWith("/cart/items") ? { messages: [] } : []), {
        status: 200,
        headers: { "content-type": "application/json" },
      }),
    );
    vi.stubGlobal("fetch", fetchMock);
    const offer = {
      ...offerFixture(),
      attrChoices: [
        {
          code: "plat.packing_slip",
          label: "Packing slip",
          required: true,
          values: [
            { value: "STANDARD", label: "Standard" },
            { value: "GIFT", label: "Gift (no prices)" },
          ],
        },
      ],
    };
    render(<BuyBox page={pageFixture({ offers: [offer] })} offer={offer} />);
    const add = (await screen.findByRole("button", { name: "Add to cart" })) as HTMLButtonElement;
    expect(add.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Packing slip"), { target: { value: "GIFT" } });
    expect(add.disabled).toBe(false);
    fireEvent.click(add);
    await vi.waitFor(() => {
      const call = fetchMock.mock.calls.map((c) => c as unknown[]).find((c) => String(c[0]).endsWith("/cart/items"));
      expect(JSON.parse(String((call?.[1] as RequestInit).body)).extAttrs).toEqual({ "plat.packing_slip": "GIFT" });
    });
    await screen.findByText("Added to your cart.");
    fireEvent.click(screen.getByRole("button", { name: "Buy now" }));
    await vi.waitFor(() => {
      const call = fetchMock.mock.calls.map((c) => c as unknown[]).find((c) => String(c[0]).endsWith("/checkout/sessions"));
      expect(JSON.parse(String((call?.[1] as RequestInit).body)).buyNowLines[0].extAttrs).toEqual({ "plat.packing_slip": "GIFT" });
    });
    fireEvent.change(screen.getByLabelText("Packing slip"), { target: { value: "" } });
    expect(add.disabled).toBe(true);
    expect(lineAttrText({ "plat.packing_slip": "GIFT" })).toBe("Packing slip: Gift");
    expect(lineAttrText(undefined)).toBe("");
    vi.unstubAllGlobals();
  });

  it("加购失败用错误提示，不出现成功确认条与去购物车按钮；再次成功后错误消失（变更 iteration-5 #838）", async () => {
    let fail = true;
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        if (!String(url).endsWith("/cart/items")) return new Response("[]", { status: 200, headers: { "content-type": "application/json" } });
        return fail
          ? new Response(JSON.stringify({ code: "TRADE_CART_LIMIT", message: "Your cart is full." }), { status: 409, headers: { "content-type": "application/json" } })
          : new Response(JSON.stringify({ messages: [] }), { status: 200, headers: { "content-type": "application/json" } });
      }),
    );
    const offer = offerFixture();
    render(<BuyBox page={pageFixture({ offers: [offer] })} offer={offer} />);
    const add = await screen.findByRole("button", { name: "Add to cart" });
    fireEvent.click(add);
    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toBe("Your cart is full.");
    expect(screen.queryByTestId("added-to-cart")).toBeNull();
    expect(screen.queryByRole("link", { name: "View cart" })).toBeNull();
    fail = false;
    fireEvent.click(add);
    await screen.findByText("Added to your cart.");
    expect(screen.queryByRole("alert")).toBeNull();
    vi.unstubAllGlobals();
  });

  it("购买区小计：紧挨按钮、随数量重新取后端计价；有优惠给优惠后预估；隐藏价格不显示（#691）", async () => {
    const subtotal = (q: number) =>
      q === 1
        ? { offerId: "1", quantity: 1, itemAmount: { amount: "179.00", currency: "USD" }, estimatedSubtotal: { amount: "179.00", currency: "USD" } }
        : { offerId: "1", quantity: 2, itemAmount: { amount: "358.00", currency: "USD" }, estimatedSubtotal: { amount: "330.00", currency: "USD" } };
    const fetchMock = vi.fn(async (url: string) => {
      const u = String(url);
      const m = /subtotal-estimate\?quantity=(\d+)/.exec(u);
      return new Response(JSON.stringify(m ? subtotal(Number(m[1])) : []), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    });
    vi.stubGlobal("fetch", fetchMock);
    const { unmount } = render(<BuyBox page={pageFixture()} offer={offerFixture()} />);
    const box = await screen.findByTestId("purchase-subtotal");
    expect(within(box).getByText("Subtotal (1 item)")).toBeTruthy();
    expect(within(box).getByText("$179.00")).toBeTruthy();
    expect(within(box).queryByText(/after discounts/)).toBeNull();
    expect(within(box).getByText("Shipping and tax are calculated at checkout.")).toBeTruthy();
    // 小计在按钮之前（同一购买区里先看到价格再点按钮）
    const buy = screen.getByRole("button", { name: "Buy now" });
    expect(box.compareDocumentPosition(buy) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "Increase quantity" }));
    await screen.findByText("Subtotal (2 items)");
    expect(screen.getByText("$358.00")).toBeTruthy();
    expect(screen.getByText("$330.00 after discounts")).toBeTruthy();
    expect(fetchMock.mock.calls.some((c) => String(c[0]).endsWith("/subtotal-estimate?quantity=2"))).toBe(true);
    unmount();

    fetchMock.mockClear();
    const hidden = offerFixture({ priceHidden: true });
    render(<BuyBox page={pageFixture({ offers: [hidden] })} offer={hidden} />);
    await screen.findByRole("button", { name: "Add to cart" });
    expect(screen.queryByTestId("purchase-subtotal")).toBeNull();
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes("subtotal-estimate"))).toBe(false);
    vi.unstubAllGlobals();
  });

  it("购买区小计：数量变化后、新结果到达前保留上一份结果（aria-busy），首次加载先占位（review 2026-12-19）", async () => {
    const body = (q: number) => ({
      offerId: "1",
      quantity: q,
      itemAmount: { amount: (179 * q).toFixed(2), currency: "USD" },
      estimatedSubtotal: { amount: (179 * q).toFixed(2), currency: "USD" },
    });
    const json = (b: unknown) => new Response(JSON.stringify(b), { status: 200, headers: { "content-type": "application/json" } });
    let releaseSecond: () => void = () => undefined;
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        const m = /subtotal-estimate\?quantity=(\d+)/.exec(String(url));
        if (!m) return json([]);
        // 第二次（数量 2）的结果由测试放行
        if (m[1] === "2") await new Promise<void>((resolve) => (releaseSecond = resolve));
        return json(body(Number(m[1])));
      }),
    );
    render(<BuyBox page={pageFixture()} offer={offerFixture()} />);
    // 首次加载：占位块在、小计块还没有
    expect(screen.getByTestId("purchase-subtotal-loading")).toBeTruthy();
    const box = await screen.findByTestId("purchase-subtotal");
    expect(screen.queryByTestId("purchase-subtotal-loading")).toBeNull();
    expect(box.getAttribute("aria-busy")).toBe("false");
    fireEvent.click(await screen.findByRole("button", { name: "Increase quantity" }));
    // 新结果未到：小计块仍在文档中，显示上一份（件数与金额对得上），标记 busy
    const stale = screen.getByTestId("purchase-subtotal");
    expect(stale.getAttribute("aria-busy")).toBe("true");
    expect(within(stale).getByText("Subtotal (1 item)")).toBeTruthy();
    expect(within(stale).getByText("$179.00")).toBeTruthy();
    let requested = false;
    await waitFor(() => {
      requested = vi.mocked(fetch).mock.calls.some((c) => String(c[0]).endsWith("/subtotal-estimate?quantity=2"));
      expect(requested).toBe(true);
    });
    releaseSecond();
    await screen.findByText("Subtotal (2 items)");
    expect(screen.getByText("$358.00")).toBeTruthy();
    expect(screen.getByTestId("purchase-subtotal").getAttribute("aria-busy")).toBe("false");
    vi.unstubAllGlobals();
  });

  it("有货：可加入购物车与立即购买；退货与保修", () => {
    render(<BuyBox page={pageFixture()} offer={offerFixture()} />);
    expect(screen.getByTestId("availability").textContent).toBe("In stock");
    const btn = screen.getByRole("button", { name: "Add to cart" });
    expect(btn).toHaveProperty("disabled", false);
    expect(screen.getByRole("button", { name: "Buy now" })).toBeTruthy();
    expect(screen.getByText("30-day returns, free return shipping")).toBeTruthy();
    expect(screen.getByText("Yuanyuan Store")).toBeTruthy();
    // 决定 A4（变更 iteration-5 #804）：3PL 发货，不宣称自营仓
    expect(screen.getByText("United States")).toBeTruthy();
  });

  it("服务券不可退与凭证查看后不退在购买前展示", () => {
    const { rerender } = render(
      <BuyBox
        page={pageFixture({})}
        offer={offerFixture({
          fulfillmentType: "VOUCHER",
          virtualTerms: { totalUses: 12, validDays: 365, allStores: true, refundPolicy: "NON_REFUNDABLE" },
        })}
      />,
    );
    expect(screen.getByText("12 uses · Valid for 365 days after purchase · All our stores")).toBeTruthy();
    expect(screen.getByText("Non-refundable")).toBeTruthy();
    rerender(<BuyBox page={pageFixture({})} offer={offerFixture({ fulfillmentType: "CREDENTIAL", virtualTerms: { delivery: "LINK" } })} />);
    expect(screen.getByText(/Refundable until you view the code/)).toBeTruthy();
  });

  it("缺货、停产、不可退与买家付退货运费", () => {
    const { rerender } = render(
      <BuyBox
        page={pageFixture({ availability: "OUT_OF_STOCK" })}
        offer={offerFixture({
          fulfillmentType: "VOUCHER",
          shopName: undefined,
          warranty: undefined,
          returnPolicy: { returnable: true, returnDays: 14, buyerPaysReturnShipping: true },
        })}
      />,
    );
    expect(screen.getByTestId("availability").textContent).toBe("Currently unavailable");
    expect(screen.getByRole("button", { name: "Out of stock" })).toBeTruthy();
    // 服务券不展示实物退货政策，改为购买前条款（迭代 5 切片 5A）
    expect(screen.queryByText("14-day returns (buyer pays return shipping)")).toBeNull();
    expect(screen.getByText("Unused uses refundable any time; refunded automatically when it expires")).toBeTruthy();
    expect(screen.queryByText("Ships from")).toBeNull();

    rerender(
      <BuyBox
        page={pageFixture({ availability: "DISCONTINUED" })}
        offer={offerFixture({ returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false } })}
      />,
    );
    expect(screen.getByTestId("availability").textContent).toBe("Discontinued");
    expect(screen.getByRole("button", { name: "No longer available" })).toBeTruthy();
    expect(screen.getByText("Not returnable")).toBeTruthy();
    // 写了法定理由的，把理由写出来（cn-#167）
    rerender(
      <BuyBox page={pageFixture({ availability: "DISCONTINUED" })} offer={offerFixture({ returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, exemptReason: "CUSTOM_MADE" } })} />,
    );
    expect(screen.getByText("Custom-made items can't be returned")).toBeTruthy();
    // 生鲜写明多少小时内可以凭照片申请退款（cn-#145）
    rerender(
      <BuyBox page={pageFixture({ availability: "DISCONTINUED" })} offer={offerFixture({ returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, qualityHours: 48 } })} />,
    );
    expect(screen.getByText(/within 48 hours of delivery or pickup/)).toBeTruthy();

    // 生鲜只能到店自提：写明，不估算快递时间（cn-#147）
    rerender(<BuyBox page={pageFixture()} offer={offerFixture({ pickupOnly: true })} />);
    expect(screen.getByText(/Store pickup only/)).toBeTruthy();
    expect(screen.queryByTestId("delivery-estimate")).toBeNull();

    rerender(<BuyBox page={pageFixture({ availability: "OUT_OF_STOCK" })} offer={undefined} />);
    expect(screen.queryByText("Returns")).toBeNull();
  });
});

describe("ProductGallery", () => {
  it("缩略图切换主图", () => {
    render(
      <ProductGallery
        title="Fan"
        images={[
          { url: "https://img.example/a.jpg", alt: "Front" },
          { url: "https://img.example/b.jpg", alt: "" },
        ]}
      />,
    );
    expect(screen.getByAltText("Front")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Show image 2 of 2" }));
    expect(screen.getByAltText("Fan").getAttribute("src")).toBe("https://img.example/b.jpg");
    expect(screen.getByRole("button", { name: "Show image 2 of 2" }).getAttribute("aria-pressed")).toBe("true");
  });

  it("单图不显示缩略图；无图显示占位", () => {
    const { rerender } = render(<ProductGallery title="Fan" images={[{ url: "https://img.example/a.jpg", alt: "A" }]} />);
    expect(screen.queryByRole("list", { name: "Product images" })).toBeNull();
    rerender(<ProductGallery title="Fan" images={[]} />);
    expect(screen.getByText("No image available")).toBeTruthy();
  });
});

describe("ProductDetail", () => {
  it("中国站：主图框正方形，要点卡片在图集旁的两栏里，其余卡片在下面，不显示发货地；缺省布局不变（cn-#110）", () => {
    const { unmount } = render(<ProductDetail page={pageFixture()} china />);
    expect(screen.getByTestId("gallery-main").className).toContain("aspect-square");
    const beside = screen.getByTestId("info-beside-buy-card");
    expect(beside.querySelector("#about-h")).toBeTruthy();
    expect(beside.querySelector("#spec-h")).toBeNull();
    expect(document.querySelectorAll("#about-h, #spec-h")).toHaveLength(2);
    expect(screen.queryByText("Ships from")).toBeNull();
    unmount();
    render(<ProductDetail page={pageFixture()} />);
    expect(screen.getByTestId("gallery-main").className).toContain("aspect-[4/5]");
    expect(screen.queryByTestId("info-beside-buy-card")).toBeNull();
    expect(document.querySelectorAll("#about-h, #spec-h")).toHaveLength(2);
  });

  it("标题、品牌、要点、规格、包装清单、图文、Prop 65 与 JSON-LD", () => {
    const { container } = render(<ProductDetail page={pageFixture()} />);
    expect(screen.getByRole("heading", { level: 1, name: "Coolio Breeze Fan Black Large" })).toBeTruthy();
    expect(screen.getByText("Coolio")).toBeTruthy();
    expect(screen.getByText("Remote control")).toBeTruthy();
    expect(screen.getByRole("rowheader", { name: "Cooling capacity" }).nextElementSibling?.textContent).toBe("8000 BTU");
    expect(screen.getByRole("rowheader", { name: "Model number" })).toBeTruthy();
    expect(screen.getByRole("heading", { name: "What's in the box" })).toBeTruthy();
    expect(screen.getByTestId("detail-html").innerHTML).toContain("<strong>description</strong>");
    expect(screen.getByText(/including Lead/).textContent).toContain("to cause cancer");
    const ld = container.querySelector('script[type="application/ld+json"]')!;
    expect(ld.innerHTML).not.toContain("</script>");
    expect(JSON.parse(ld.innerHTML).offers.price).toBe("179.00");
    // 主图与媒体中重复的图片只出现一次
    expect(screen.getAllByRole("button", { name: /Show image/ })).toHaveLength(2);
  });

  it("停产页展示同类推荐：可见价格、隐藏价格；非停产或无推荐不渲染", () => {
    const similar = [
      {
        productId: "21",
        familyId: "88",
        title: "Breeze 6000",
        brandName: "Coolio",
        mainImage: "https://img.example/b.jpg",
        url: "/p/coolio-breeze-88?v=21",
        minPrice: { amount: "149.00", currency: "USD" },
        priceHidden: false,
      },
      { productId: "22", familyId: "89", title: "Arctic 5000", url: "/p/coolio-arctic-89?v=22", priceHidden: true },
    ];
    const { rerender } = render(<ProductDetail page={pageFixture({ status: "RETIRED", similar })} />);
    const region = screen.getByRole("region", { name: "Similar items" });
    expect(region.querySelectorAll("li")).toHaveLength(2);
    expect(screen.getByRole("link", { name: /Breeze 6000/ }).getAttribute("href")).toBe("/p/coolio-breeze-88?v=21");
    expect(screen.getByText("$149.00")).toBeTruthy();
    expect(screen.getByText("See price in cart")).toBeTruthy();
    rerender(<ProductDetail page={pageFixture({ similar })} />);
    expect(screen.queryByRole("region", { name: "Similar items" })).toBeNull();
    rerender(<ProductDetail page={pageFixture({ status: "RETIRED", similar: [] })} />);
    expect(screen.queryByRole("region", { name: "Similar items" })).toBeNull();
  });

  it("面包屑：首页 → 前台类目路径，链接到类目页；没有类目路径时不渲染（变更 iteration-5 #810）", () => {
    const breadcrumbs = [
      { id: "1", name: "Home & Kitchen", slug: "home-kitchen" },
      { id: "11", name: "Fans", slug: "fans" },
    ];
    const { rerender, container } = render(<ProductDetail page={pageFixture({ breadcrumbs })} />);
    const nav = screen.getByRole("navigation", { name: "Breadcrumb" });
    expect([...nav.querySelectorAll("a")].map((a) => [a.textContent, a.getAttribute("href")])).toEqual([
      ["Home", "/"],
      ["Home & Kitchen", "/c/home-kitchen-1"],
      ["Fans", "/c/fans-11"],
    ]);
    expect(container.innerHTML).toContain('"@type":"BreadcrumbList"');
    rerender(<ProductDetail page={pageFixture({ breadcrumbs: [] })} />);
    expect(screen.queryByRole("navigation", { name: "Breadcrumb" })).toBeNull();
  });

  it("停产提示；Prop 65 生殖毒性与两者；缺省内容不渲染", () => {
    const { rerender } = render(
      <ProductDetail page={pageFixture({ status: "RETIRED", prop65: { warningType: "REPRO", chemicals: [] } })} />,
    );
    expect(screen.getByRole("note").textContent).toBe("This product has been discontinued.");
    expect(screen.getByText(/reproductive harm/).textContent).not.toContain("including");
    rerender(<ProductDetail page={pageFixture({ prop65: { warningType: "BOTH" } })} />);
    expect(screen.getByText(/cancer and birth defects/)).toBeTruthy();
    rerender(
      <ProductDetail
        page={pageFixture({
          title: undefined,
          brandName: undefined,
          prop65: undefined,
          attrs: [],
          inTheBox: [],
          bulletPoints: [],
          detailHtml: undefined,
          media: undefined,
          mainImage: undefined,
        })}
      />,
    );
    expect(screen.queryByRole("heading", { name: "Specifications" })).toBeNull();
    expect(screen.queryByRole("heading", { name: "Product description" })).toBeNull();
    expect(screen.getByText("No image available")).toBeTruthy();
  });
});

describe("第三方商家公示（#1069）", () => {
  const seller = { shopName: "Acme", legalName: "Acme LLC", address: "1 Main St, San Francisco, CA 94105, US", homeAddress: false, phone: "+1 415 555 0100", email: "shop@acme.test" };
  it("显示主体与联系方式，举报可在线也可打电话；不写我们的发货地", () => {
    render(<ProductDetail page={pageFixture({ offers: [offerFixture({ seller })] })} servicePhone="(800) 555-0199" />);
    const card = screen.getByTestId("seller-info");
    expect(card.textContent).toContain("Acme LLC");
    expect(card.textContent).toContain("1 Main St");
    expect(card.textContent).not.toContain("Registration number");
    expect(within(card).getByRole("link", { name: "Report online" }).getAttribute("href")).toMatch(/^\/report\?offerId=\d+$/);
    expect(screen.getByTestId("seller-report-phone").getAttribute("href")).toBe("tel:8005550199");
    expect(within(screen.getByTestId("assurances")).queryByText("Ships from")).toBeNull();
  });
  it("住宅经营只显示州并说明；没配客服电话就不显示电话；自营没有这张卡片", () => {
    const { rerender } = render(<ProductDetail page={pageFixture({ offers: [offerFixture({ seller: { ...seller, address: "CA, US", homeAddress: true } })] })} />);
    expect(screen.getByText(/works from home/)).toBeTruthy();
    expect(screen.queryByTestId("seller-report-phone")).toBeNull();
    rerender(<ProductDetail page={pageFixture()} />);
    expect(screen.queryByTestId("seller-info")).toBeNull();
  });
  it("中国站可查看营业执照；自营商品有自营标识，商家商品没有（#1073）", () => {
    const inChina = (offer: ReturnType<typeof offerFixture>) => (
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN" }}>
        <ProductDetail page={pageFixture({ offers: [offer] })} />
      </SiteParamsProvider>
    );
    const { rerender } = render(inChina(offerFixture({ seller: { ...seller, licenseUrl: "/api/buyer/v1/sellers/9/license" } })));
    expect(within(screen.getByTestId("seller-info")).getByRole("link", { name: "View" }).getAttribute("href")).toBe("/api/buyer/v1/sellers/9/license");
    expect(screen.queryByText("Sold by us")).toBeNull();
    rerender(inChina(offerFixture({ selfOperated: true })));
    expect(screen.getByText("Sold by us")).toBeTruthy();
  });
});

describe("ProductUnavailable", () => {
  it("说明已下线并给出继续购物的入口", () => {
    render(<ProductUnavailable />);
    expect(screen.getByRole("heading", { level: 1, name: "This item is no longer available" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Continue shopping" }).getAttribute("href")).toBe("/");
  });
});

describe("到货通知按钮（切片 U1）", () => {
  const button = () => screen.queryByRole("button", { name: "Email me when it's back" });

  it("库存无货的实物显示", () => {
    render(<BuyBox page={pageFixture({ availability: "OUT_OF_STOCK" })} offer={offerFixture({ inStock: false, purchasable: false, fulfillmentType: "PHYSICAL" })} />);
    expect(button()).toBeTruthy();
  });

  it("有库存但没有有效价格：不显示（后端也不接受）", () => {
    render(<BuyBox page={pageFixture({ availability: "OUT_OF_STOCK" })} offer={offerFixture({ inStock: true, purchasable: false, price: undefined, fulfillmentType: "PHYSICAL" })} />);
    expect(button()).toBeNull();
  });

  it("停产与虚拟商品不显示", () => {
    const { unmount } = render(<BuyBox page={pageFixture({ availability: "DISCONTINUED" })} offer={offerFixture({ inStock: false, purchasable: false, fulfillmentType: "PHYSICAL" })} />);
    expect(button()).toBeNull();
    unmount();
    render(<BuyBox page={pageFixture({ availability: "OUT_OF_STOCK" })} offer={offerFixture({ inStock: false, purchasable: false, fulfillmentType: "CREDENTIAL" })} />);
    expect(button()).toBeNull();
  });
});
