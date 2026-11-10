import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import { aggregateRatingLd, disclosures, reviewsQuery, starPercent, type RatingSummary } from "@/lib/reviews";
import { productJsonLd } from "@/lib/product";
import { pageFixture } from "@/lib/product.fixture";
import { ProductReviews, RatingBadge } from "./product-reviews";
import { ReviewForm } from "./my-reviews";
import { ReviewEmailOptOut } from "./opt-out";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const SUMMARY: RatingSummary = {
  familyId: "9007199254740993",
  average: 4.3,
  count: 3,
  starCounts: { "5": 2, "4": 0, "3": 0, "2": 0, "1": 1 } as unknown as RatingSummary["starCounts"],
  mediaCount: 1,
};

function mockFetch(handler: (url: string, init?: RequestInit) => unknown) {
  const calls: { url: string; init?: RequestInit }[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url: String(url), init });
      const body = handler(String(url), init);
      return new Response(body === undefined ? null : JSON.stringify(body), {
        status: body === undefined ? 204 : 200,
        headers: { "Content-Type": "application/json" },
      });
    }),
  );
  return calls;
}

describe("JSON-LD aggregateRating", () => {
  it("有评价时输出（一位小数、评价数、满分 5），无评价时不输出", () => {
    expect(aggregateRatingLd(SUMMARY)).toEqual({
      "@type": "AggregateRating",
      ratingValue: "4.3",
      reviewCount: 3,
      bestRating: 5,
      worstRating: 1,
    });
    expect(aggregateRatingLd({ ...SUMMARY, count: 0, average: undefined })).toBeUndefined();
    expect(aggregateRatingLd(null)).toBeUndefined();
    const withRating = productJsonLd(pageFixture(), "https://shop.example.com", aggregateRatingLd(SUMMARY));
    expect(withRating.aggregateRating).toMatchObject({ ratingValue: "4.3", reviewCount: 3 });
    const without = productJsonLd(pageFixture(), "https://shop.example.com", aggregateRatingLd(null));
    expect("aggregateRating" in without).toBe(false);
  });

  it("分布百分比、查询串与披露标注", () => {
    expect(starPercent(SUMMARY, 5)).toBe(67);
    expect(starPercent(SUMMARY, 1)).toBe(33);
    expect(starPercent(null, 5)).toBe(0);
    expect(reviewsQuery({ star: 1, withMedia: true, productId: "7", sort: "MOST_HELPFUL", page: 2 })).toBe(
      "star=1&withMedia=true&productId=7&sort=MOST_HELPFUL&page=2&size=10",
    );
    expect(disclosures({ incentivized: true, authorRelation: "EMPLOYEE" }, testT("lib.reviews"))).toEqual([
      "Employee review",
      "Incentivized review: the reviewer received this product for free",
    ]);
    expect(disclosures({ incentivized: false, authorRelation: "BUYER" }, testT("lib.reviews"))).toEqual([]);
  });
});

describe("ProductReviews", () => {
  it("汇总、列表、已验证购买、追评与商家回复；按星级与规格筛选重新请求", async () => {
    const calls = mockFetch((url) =>
      url.includes("/reviews?")
        ? {
            items: [
              {
                reviewId: "11",
                nickname: "J***n",
                verifiedPurchase: true,
                incentivized: true,
                authorRelation: "BUYER",
                rating: 1,
                content: "Cap cracked on day one.",
                images: [],
                helpfulCount: 2,
                publishedAt: "2026-11-02T12:00:00Z",
                followUp: { reviewId: "12", content: "Replacement works.", publishedAt: "2026-11-03T12:00:00Z" },
                sellerReply: "Sorry about that.",
              },
            ],
            total: 1,
            page: 1,
            size: 10,
          }
        : SUMMARY,
    );
    render(<ProductReviews familyId="9007199254740993" productId="5" initialSummary={SUMMARY} />);
    expect(await screen.findByText("Cap cracked on day one.")).toBeTruthy();
    expect(screen.getByText("Verified Purchase")).toBeTruthy();
    expect(screen.getByTestId("disclosure").textContent).toContain("Incentivized review");
    expect(screen.getByText("Replacement works.")).toBeTruthy();
    expect(screen.getByText("Sorry about that.")).toBeTruthy();
    expect(screen.getByText("4.3 out of 5")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /^1 star/ }));
    await waitFor(() => expect(calls.some((c) => c.url.includes("star=1"))).toBe(true));
    fireEvent.click(screen.getByLabelText("This option only"));
    await waitFor(() => expect(calls.some((c) => c.url.includes("productId=5"))).toBe(true));
  });

  it("没有评价时提示，不显示分数", () => {
    mockFetch(() => ({ items: [], total: 0, page: 1, size: 10 }));
    render(<ProductReviews familyId="1" initialSummary={{ ...SUMMARY, count: 0, average: undefined }} />);
    expect(screen.getByText(/No reviews yet/)).toBeTruthy();
    render(<RatingBadge summary={{ ...SUMMARY, count: 0 }} />);
    expect(screen.queryByTestId("rating-badge")).toBeNull();
  });
});

describe("ReviewForm", () => {
  it("未选星级不能提交；提交带 itemId、星级与正文", async () => {
    const calls = mockFetch(() => ({ reviewId: "9", status: "PUBLISHED", updated: false }));
    const done = vi.fn();
    render(<ReviewForm itemId="77" followUp={false} onDone={done} onCancel={() => undefined} />);
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    expect(await screen.findByText("Choose a star rating.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "4 stars" }));
    fireEvent.change(screen.getByLabelText("Your review"), { target: { value: "Good." } });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    await waitFor(() => expect(done).toHaveBeenCalledWith("PUBLISHED"));
    const post = calls.find((c) => c.url.endsWith("/api/buyer/v1/reviews"));
    expect(JSON.parse(String(post?.init?.body))).toEqual({ itemId: "77", rating: 4, content: "Good.", imageKeys: [] });
  });
});

describe("ReviewEmailOptOut", () => {
  it("确认后才提交令牌（不在打开页面时自动退订）", async () => {
    const calls = mockFetch(() => ({ optedOut: true }));
    render(<ReviewEmailOptOut token="1.abc" />);
    expect(calls.filter((c) => c.url.includes("opt-out-by-token"))).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: "Stop review emails" }));
    expect(await screen.findByText("You're unsubscribed")).toBeTruthy();
    expect(JSON.parse(String(calls.find((c) => c.url.includes("opt-out-by-token"))?.init?.body))).toEqual({
      token: "1.abc",
    });
  });
});
