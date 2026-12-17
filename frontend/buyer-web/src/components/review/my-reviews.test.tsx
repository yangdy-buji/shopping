import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { afterEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import MyReviewsPage from "@/app/account/reviews/page";
import ReviewOptOutPage from "@/app/reviews/opt-out/page";
import {
  averageText,
  fetchRatingSummary,
  rejectReasonText,
  reviewDate,
  reviewStatusText,
} from "@/lib/reviews";
import { MyReviews, ReviewForm } from "./my-reviews";
import { ReviewEmailOptOut } from "./opt-out";
import { ProductReviews, Stars } from "./product-reviews";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

type Handler = (url: string, init?: RequestInit) => { status?: number; body?: unknown } | undefined;

function mock(handler: Handler) {
  const calls: { url: string; method: string; body?: unknown }[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const u = String(url);
      calls.push({ url: u, method: init?.method ?? "GET", body: typeof init?.body === "string" ? JSON.parse(init.body) : undefined });
      const r = handler(u, init) ?? { status: 404, body: { code: "COMMON_NOT_FOUND", message: "Not found" } };
      const status = r.status ?? 200;
      if (status === 204) return new Response(null, { status });
      return new Response(JSON.stringify(r.body ?? {}), { status, headers: { "Content-Type": "application/json" } });
    }),
  );
  return calls;
}

const PENDING = [
  {
    itemId: "1",
    orderNo: "S1",
    productId: "7",
    familyId: "3",
    title: "Trail Bottle",
    variantText: "Blue",
    image: "https://img.example/a.jpg",
    expiresAt: "2027-02-01T00:00:00Z",
  },
  {
    itemId: "2",
    orderNo: "S2",
    productId: "7",
    familyId: "3",
    title: "Trail Bottle",
    expiresAt: "2027-02-01T00:00:00Z",
    reviewedReviewId: "50",
    canFollowUp: true,
  },
];

const MINE = {
  items: [
    {
      reviewId: "50",
      followUp: false,
      itemId: "2",
      title: "Trail Bottle",
      rating: 1,
      content: "Call me at 415-555-0134",
      status: "REJECTED",
      rejectReason: "PERSONAL_INFO",
      images: [
        { key: "k1", url: "https://signed.example/1", status: "PENDING" },
        { key: "k2", status: "REJECTED" },
      ],
    },
    { reviewId: "51", followUp: true, itemId: "2", title: "Trail Bottle", content: "Later", status: "PUBLISHED", images: [] },
  ],
  total: 2,
  page: 1,
  size: 20,
};

function myReviewsRoutes(extra?: Handler): Handler {
  return (url, init) => {
    const hit = extra?.(url, init);
    if (hit) return hit;
    if (url.endsWith("/reviews/pending")) return { body: PENDING };
    if (url.includes("/reviews/mine")) return { body: MINE };
    if (url.endsWith("/reviews/invitations")) return { body: { optedOut: false } };
    return undefined;
  };
}

describe("MyReviews", () => {
  it("待评价（?order= 的排前）、写评价、未通过原因、更新与追评入口", async () => {
    const calls = mock(
      myReviewsRoutes((url, init) =>
        url.endsWith("/api/buyer/v1/reviews") && init?.method === "POST"
          ? { body: { reviewId: "9", status: "PENDING", updated: false } }
          : undefined,
      ),
    );
    render(<MyReviews order="S2" />);
    const items = await screen.findAllByTestId("pending-item");
    expect(within(items[0]).getByText(/Order S2/)).toBeTruthy();
    expect(within(items[0]).getByRole("button", { name: "Update your review" })).toBeTruthy();
    expect(within(items[0]).getByRole("button", { name: "Add a follow-up" })).toBeTruthy();
    expect(within(items[1]).getByRole("button", { name: "Write a review" })).toBeTruthy();
    expect(screen.getByText(/Not published: It contains personal information/)).toBeTruthy();
    expect(screen.getByText("Being checked")).toBeTruthy();
    expect(screen.getByText("(follow-up)")).toBeTruthy();

    fireEvent.click(within(items[1]).getByRole("button", { name: "Write a review" }));
    fireEvent.click(screen.getByRole("button", { name: "5 stars" }));
    fireEvent.change(screen.getByLabelText("Your review"), { target: { value: "Solid." } });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    expect(await screen.findByText(/will appear after it is checked/)).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ itemId: "1", rating: 5, content: "Solid.", imageKeys: [] });
  });

  it("追评不要星级；取消关闭表单；发布成功的提示", async () => {
    const calls = mock(
      myReviewsRoutes((url) =>
        url.endsWith("/reviews/follow-ups") ? { body: { reviewId: "51", status: "PUBLISHED", updated: false } } : undefined,
      ),
    );
    render(<MyReviews />);
    fireEvent.click(await screen.findByRole("button", { name: "Add a follow-up" }));
    expect(screen.queryByRole("button", { name: "5 stars" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByLabelText("Your follow-up")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Add a follow-up" }));
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    expect(await screen.findByText("Write your review.")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Your follow-up"), { target: { value: "Still good." } });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    expect(await screen.findByText(/Your review is published/)).toBeTruthy();
    expect(calls.find((c) => c.url.endsWith("/follow-ups"))?.body).toEqual({ itemId: "2", content: "Still good.", imageKeys: [] });
  });

  it("删除须确认；关闭邀评邮件", async () => {
    const calls = mock(
      myReviewsRoutes((url, init) => {
        if (init?.method === "DELETE") return { status: 204 };
        if (url.endsWith("/invitations/opt-out")) return { body: { optedOut: true } };
        return undefined;
      }),
    );
    const confirm = vi.fn(() => false);
    vi.stubGlobal("confirm", confirm);
    render(<MyReviews />);
    const del = await screen.findByRole("button", { name: "Delete review" });
    fireEvent.click(del);
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    confirm.mockReturnValue(true);
    fireEvent.click(del);
    expect(await screen.findByText("Your review was deleted.")).toBeTruthy();
    expect(calls.find((c) => c.method === "DELETE")?.url).toContain("/reviews/50");
    fireEvent.click(screen.getByRole("button", { name: "Stop review emails" }));
    expect(await screen.findByTestId("opted-out")).toBeTruthy();
  });

  it("中国站买家只有手机号：不显示邀评邮件设置（cn-#76）", async () => {
    mock(myReviewsRoutes(() => undefined));
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_PARAMS, country: "CN" }}>
        <MyReviews />
      </SiteParamsProvider>,
    );
    expect(await screen.findByRole("button", { name: "Delete review" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Stop review emails" })).toBeNull();
  });

  it("没有待评价与评价时的空状态；加载失败可重试", async () => {
    let fail = true;
    mock((url) => {
      if (fail) return { status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } };
      if (url.endsWith("/reviews/pending")) return { body: [] };
      if (url.includes("/reviews/mine")) return { body: { items: [], total: 0 } };
      return { body: { optedOut: true } };
    });
    render(<MyReviews />);
    expect(await screen.findByRole("alert")).toBeTruthy();
    fail = false;
    fireEvent.click(screen.getByRole("button", { name: /try again|retry/i }));
    expect(await screen.findByText("Nothing to review right now")).toBeTruthy();
    expect(screen.getByText(/haven't written any reviews/)).toBeTruthy();
    expect(screen.getByTestId("opted-out")).toBeTruthy();
  });
});

describe("ReviewForm 图片", () => {
  const file = (type: string, size = 10) => {
    const f = new File(["x"], "a.jpg", { type });
    Object.defineProperty(f, "size", { value: size });
    return f;
  };

  it("拒绝不支持的格式；上传后提交带 key", async () => {
    const calls = mock((url) => {
      if (url.endsWith("/reviews/media-uploads"))
        return { body: { key: "review-upload/1/rvu_a", uploadUrl: "https://s3.example/put", expiresAt: "2027-01-01T00:00:00Z" } };
      if (url.startsWith("https://s3.example")) return { body: {} };
      if (url.endsWith("/api/buyer/v1/reviews")) return { body: { reviewId: "9", status: "PUBLISHED" } };
      return undefined;
    });
    const done = vi.fn();
    const form = <ReviewForm itemId="7" followUp={false} onDone={done} onCancel={() => undefined} />;
    render(form);
    fireEvent.change(screen.getByLabelText(/Add photos/), { target: { files: [file("image/gif")] } });
    expect(await screen.findByText(/must be JPEG, PNG or WebP/)).toBeTruthy();
    cleanup();
    render(form);
    fireEvent.change(screen.getByLabelText(/Add photos/), { target: { files: [file("image/jpeg")] } });
    expect(await screen.findByText(/1 photo\(s\) added/)).toBeTruthy();
    expect(calls.find((c) => c.url.startsWith("https://s3.example"))?.method).toBe("PUT");
    fireEvent.click(screen.getByRole("button", { name: "3 stars" }));
    fireEvent.change(screen.getByLabelText("Your review"), { target: { value: "Okay." } });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    await waitFor(() => expect(done).toHaveBeenCalledWith("PUBLISHED"));
    expect(calls.find((c) => c.url.endsWith("/api/buyer/v1/reviews"))?.body).toMatchObject({
      imageKeys: ["review-upload/1/rvu_a"],
    });
  });

  it("上传与提交失败显示后端文案", async () => {
    mock((url) => {
      if (url.endsWith("/reviews/media-uploads"))
        return { status: 422, body: { code: "REVIEW_MEDIA_UNAVAILABLE", message: "Photo uploads are not available right now." } };
      return { status: 422, body: { code: "REVIEW_ELIGIBILITY_EXPIRED", message: "The review period for this item has ended." } };
    });
    render(<ReviewForm itemId="7" followUp={false} onDone={() => undefined} onCancel={() => undefined} />);
    fireEvent.change(screen.getByLabelText(/Add photos/), { target: { files: [file("image/png")] } });
    expect(await screen.findByText("Photo uploads are not available right now.")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "1 star" }));
    fireEvent.change(screen.getByLabelText("Your review"), { target: { value: "Late." } });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    expect(await screen.findByText("The review period for this item has ended.")).toBeTruthy();
  });
});

describe("ProductReviews 交互", () => {
  const SUMMARY = {
    familyId: "3",
    average: 4,
    count: 11,
    starCounts: { "5": 5, "4": 3, "3": 1, "2": 1, "1": 1 },
    mediaCount: 1,
  } as never;
  const review = (id: string) => ({
    reviewId: id,
    nickname: "J***n",
    verifiedPurchase: true,
    rating: 4,
    content: `Review ${id}`,
    images: ["https://img.example/r.jpg"],
    helpfulCount: 1,
    edited: true,
    variantText: "Blue",
    publishedAt: "2026-11-02T12:00:00Z",
  });

  it("排序、带图筛选、翻页追加、未登录投票提示、举报", async () => {
    const calls = mock((url, init) => {
      if (url.includes("/helpful")) return { status: 401, body: { code: "COMMON_UNAUTHORIZED", message: "Sign in" } };
      if (url.includes("/report") && init?.method === "POST") return { status: 204 };
      if (url.includes("/reviews?")) {
        const page = new URL(url, "http://x").searchParams.get("page");
        return { body: { items: [review(page === "2" ? "b" : "a")], total: 2, page: Number(page), size: 10 } };
      }
      return undefined;
    });
    render(<ProductReviews familyId="3" productId="7" initialSummary={SUMMARY} />);
    expect(await screen.findByText("Review a")).toBeTruthy();
    expect(screen.getByText("(Edited)")).toBeTruthy();
    expect(screen.getByText("1 person found this helpful")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Show more reviews" }));
    expect(await screen.findByText("Review b")).toBeTruthy();
    expect(screen.getByText("Review a")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Sort by"), { target: { value: "MOST_HELPFUL" } });
    await waitFor(() => expect(calls.some((c) => c.url.includes("sort=MOST_HELPFUL"))).toBe(true));
    fireEvent.click(screen.getByLabelText("With photos"));
    await waitFor(() => expect(calls.some((c) => c.url.includes("withMedia=true"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /^2 star/ }));
    fireEvent.click(await screen.findByRole("button", { name: /Clear 2-star filter/ }));

    fireEvent.click((await screen.findAllByRole("button", { name: "Helpful" }))[0]);
    expect(await screen.findByText("Please sign in first.")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: "Report" })[0]);
    fireEvent.change(screen.getByLabelText("Report reason"), { target: { value: "FAKE" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit report" }));
    expect(await screen.findByText(/We'll review this report/)).toBeTruthy();
    expect(calls.find((c) => c.url.includes("/report"))?.body).toEqual({ reason: "FAKE" });
  });

  it("没有首屏汇总时自行获取；列表失败显示错误；筛选无结果", async () => {
    mock((url) => {
      if (url.includes("rating-summary")) return { body: { familyId: "3", average: 5, count: 1, starCounts: { "5": 1 } } };
      if (url.includes("star=1")) return { body: { items: [], total: 0 } };
      return { status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } };
    });
    render(<ProductReviews familyId="3" initialSummary={null} />);
    expect(await screen.findByText("5.0 out of 5")).toBeTruthy();
    expect(await screen.findByRole("alert")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /^1 star/ }));
    expect(await screen.findByText("No reviews match these filters.")).toBeTruthy();
  });

  it("星级读屏文案", () => {
    render(<Stars value={4.5} />);
    expect(screen.getByRole("img", { name: "4.5 out of 5 stars" })).toBeTruthy();
  });
});

describe("路由与工具", () => {
  it("我的评价页：未取到会话前骨架屏；不收录", async () => {
    vi.stubGlobal("fetch", vi.fn(() => new Promise(() => {})));
    render(await MyReviewsPage({ searchParams: Promise.resolve({ order: "S1" }) }));
    expect(screen.getByRole("status", { name: "Loading" })).toBeTruthy();
    cleanup();
    render(await MyReviewsPage({ searchParams: Promise.resolve({ order: ["a", "b"] }) }));
    expect(screen.getByRole("status", { name: "Loading" })).toBeTruthy();
  });

  it("退出页：无令牌时按钮禁用；令牌无效显示错误", async () => {
    render(await ReviewOptOutPage({ searchParams: Promise.resolve({}) }));
    expect((screen.getByRole("button", { name: "Stop review emails" }) as HTMLButtonElement).disabled).toBe(true);
    cleanup();
    mock(() => ({ status: 400, body: { code: "REVIEW_INPUT_INVALID", message: "This link is invalid." } }));
    render(<ReviewEmailOptOut token="bad" />);
    fireEvent.click(screen.getByRole("button", { name: "Stop review emails" }));
    expect(await screen.findByText("This link is invalid.")).toBeTruthy();
  });

  it("文案与格式", async () => {
    expect(reviewStatusText("PUBLISHED", testT("lib.reviews"))).toBe("Published");
    expect(reviewStatusText("PENDING", testT("lib.reviews"))).toBe("Under review");
    expect(reviewStatusText("REJECTED", testT("lib.reviews"))).toBe("Not published");
    expect(reviewStatusText("OTHER", testT("lib.reviews"))).toBe("OTHER");
    expect(reviewStatusText(undefined, testT("lib.reviews"))).toBe("");
    expect(rejectReasonText("SPAM", testT("lib.reviews"))).toContain("spam");
    expect(rejectReasonText("UNKNOWN", testT("lib.reviews"))).toContain("guidelines");
    expect(rejectReasonText(null, testT("lib.reviews"))).toBe("");
    expect(reviewDate("2026-11-02T12:00:00Z")).toBe("Nov 2, 2026");
    expect(reviewDate()).toBe("");
    expect(averageText(null)).toBe("");
    mock(() => ({ status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } }));
    expect(await fetchRatingSummary("3")).toBeNull();
    mock(() => ({ body: { familyId: "3", count: 2, average: 4.5 } }));
    expect((await fetchRatingSummary("3"))?.count).toBe(2);
  });
});
