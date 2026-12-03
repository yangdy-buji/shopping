import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { PromotionDetailView, type PromotionDetail } from "./promotion-detail";

/** 活动详情（C4-2c，cn-#45）：阶梯、包邮、买赠、特价是否参与、适用范围与适用商品入口。 */
afterEach(cleanup);

const usd = (amount: string) => ({ amount, currency: "USD" });

describe("活动详情", () => {
  it("满减阶梯、包邮门槛、按金额买赠、全场与适用商品入口", () => {
    const p: PromotionDetail = {
      promotionId: "5",
      type: "ORDER_THRESHOLD",
      label: "Save $5 on $50+",
      startAt: "2026-12-01T08:00:00Z",
      endAt: "2026-12-31T08:00:00Z",
      tiers: [
        { threshold: usd("50.00"), discount: usd("5.00") },
        { threshold: usd("100.00"), discount: usd("15.00") },
      ],
      freeShipping: { threshold: usd("35.00"), shippingMethods: ["STANDARD"] },
      gift: {
        trigger: "AMOUNT",
        threshold: "80",
        chooseCount: 2,
        repeatable: true,
        perOrderMax: 3,
        perBuyerLimit: 1,
        pool: [],
        returnPolicyText: "Gifts must be returned with the item.",
      },
      includeSalePrice: false,
      scope: { allItems: true, excludeProductIds: ["9"] },
      qualifyingItemsPath: "/search?promotion=5",
    };
    render(<PromotionDetailView promotion={p} />);
    expect(screen.getByRole("heading", { level: 1 }).textContent).toBe(
      "Save $5 on $50+",
    );
    expect(screen.getByTestId("promotion-period").textContent).toContain(
      "2026",
    );
    expect(screen.getByTestId("promotion-tiers").textContent).toContain(
      "Spend $50.00, save $5.00",
    );
    expect(screen.getByTestId("promotion-tiers").textContent).toContain(
      "Spend $100.00, save $15.00",
    );
    expect(screen.getByTestId("promotion-free-shipping").textContent).toBe(
      "Free shipping on orders of $35.00+",
    );
    const gift = screen.getByTestId("promotion-gift").textContent ?? "";
    expect(gift).toContain("Spend $80.00 and choose 2 free gifts");
    expect(gift).toContain("up to 3 per order");
    expect(gift).toContain("Limit 1 per customer.");
    expect(gift).toContain("Gifts must be returned with the item.");
    expect(
      screen.getByText("Sale items don't count toward this offer."),
    ).toBeTruthy();
    expect(screen.getByTestId("promotion-scope").textContent).toBe(
      "All items, except any listed exclusions.",
    );
    expect(screen.getByText("Some items are excluded.")).toBeTruthy();
    expect(
      screen
        .getByRole("link", { name: "Shop eligible items" })
        .getAttribute("href"),
    ).toBe("/search?promotion=5");
  });

  it("长期有效、按件买赠、无门槛包邮、指定商品；站外路径不给链接", () => {
    render(
      <PromotionDetailView
        promotion={{
          promotionId: "6",
          label: "Buy 3, get a gift",
          startAt: "2026-12-01T08:00:00Z",
          freeShipping: { threshold: usd("0.00") },
          gift: {
            trigger: "QUANTITY",
            threshold: "3",
            chooseCount: 1,
            pool: [],
          },
          includeSalePrice: true,
          scope: { allItems: false },
          qualifyingItemsPath: "//evil.test/x",
        }}
      />,
    );
    expect(screen.getByTestId("promotion-period").textContent).toContain(
      "no end date",
    );
    expect(screen.queryByTestId("promotion-tiers")).toBeNull();
    expect(screen.getByTestId("promotion-free-shipping").textContent).toBe(
      "Free shipping",
    );
    expect(screen.getByTestId("promotion-gift").textContent).toContain(
      "Buy 3 items and choose 1 free gift",
    );
    expect(
      screen.getByText("Sale items count toward this offer."),
    ).toBeTruthy();
    expect(screen.getByTestId("promotion-scope").textContent).toBe(
      "Selected items only.",
    );
    expect(screen.queryByRole("link")).toBeNull();
  });
});
