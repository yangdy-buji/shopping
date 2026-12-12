import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { filterMenu, MENU } from "../../menu";
import { calls, pick, renderPage, serve } from "../../test-utils";
import { CustomerReviewsPage } from "./CustomerReviewsPage";

afterEach(() => {
  cleanup();
  calls.length = 0;
  vi.unstubAllGlobals();
});

const task = {
  reviewId: "501",
  followUp: false,
  productId: "7",
  familyId: "3",
  title: "Trail Bottle",
  rating: 1,
  content: "Call me at 415-555-0134",
  status: "PENDING",
  ruleCodes: ["PII"],
  reportCount: 0,
  pendingImageCount: 1,
  createdAt: "2026-11-03T10:00:00Z",
};
const review = {
  reviewId: "501",
  followUp: false,
  userId: "42",
  productId: "7",
  familyId: "3",
  title: "Trail Bottle",
  nickname: "J***n",
  rating: 1,
  content: "Call me at 415-555-0134",
  status: "PENDING",
  incentivized: false,
  authorRelation: "BUYER",
  helpfulCount: 0,
  hasImages: true,
  createdAt: "2026-11-03T10:00:00Z",
};
const detail = {
  review,
  orderNo: "SO1",
  images: [{ imageId: "901", status: "PENDING", url: "https://signed.example/1" }],
  revisions: [],
  moderations: [{ stage: "AUTO", result: "SUSPECT", ruleCodes: ["PII"], createdAt: "2026-11-03T10:00:00Z" }],
  reports: [],
};

describe("评价管理", () => {
  it("菜单：review:moderate 或 review:reply 可见", () => {
    const find = (perms: string[]) =>
      filterMenu(MENU, new Set(perms))
        .flatMap((g) => g.children ?? [])
        .flatMap((n) => n.children ?? [n])
        .some((n) => n.key === "customer-reviews");
    expect(find(["review:moderate"])).toBe(true);
    expect(find(["review:reply"])).toBe(true);
    expect(find(["product:review"])).toBe(false);
  });

  it("队列 → 详情 → 驳回一张图后通过；不通过须选原因", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["review:moderate", "review:reply"] } },
      { path: "/api/admin/v1/customer-reviews/queue", body: { items: [task], total: 1 } },
      { method: "POST", path: "/api/admin/v1/customer-reviews/501/decision", body: detail },
      { path: "/api/admin/v1/customer-reviews/501", body: detail },
    );
    renderPage(<CustomerReviewsPage />);
    expect(await screen.findByText("个人信息")).toBeTruthy();
    expect(screen.getByText("图片 1")).toBeTruthy();
    fireEvent.click(screen.getByText("501"));
    expect(await screen.findByText("驳回此图")).toBeTruthy();
    expect((screen.getByRole("button", { name: /不通过/ }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByText("驳回此图"));
    fireEvent.click(screen.getByRole("button", { name: /^通\s*过$/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/501/decision"))?.body).toEqual({
        pass: true,
        rejectedImageIds: ["901"],
      }),
    );
    await pick("不通过原因", "含个人信息");
    // 上一次“通过”的请求结束前按钮处于 loading，点击会被忽略（机器忙时偶发）：等按钮可点再点
    const reject = screen.getByRole("button", { name: /不通过/ }) as HTMLButtonElement;
    await waitFor(() => expect(reject.disabled || reject.classList.contains("ant-btn-loading")).toBe(false));
    fireEvent.click(reject);
    await waitFor(() =>
      expect(calls.filter((c) => c.path.endsWith("/501/decision")).at(-1)?.body).toEqual({
        pass: false,
        reasonCode: "PERSONAL_INFO",
        rejectedImageIds: [],
      }),
    );
  });

  it("只有回复权限：不显示审核队列，已发布主评可回复", async () => {
    const published = { ...review, status: "PUBLISHED" };
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["review:reply"] } },
      { method: "POST", path: "/api/admin/v1/customer-reviews/501/reply", body: { ...detail, review: published } },
      { path: "/api/admin/v1/customer-reviews/501", body: { ...detail, review: published, images: [] } },
      { path: "/api/admin/v1/customer-reviews", body: { items: [published], total: 1 } },
    );
    renderPage(<CustomerReviewsPage />);
    fireEvent.click(await screen.findByText("501"));
    expect(screen.queryByText("审核队列")).toBeNull();
    fireEvent.change(await screen.findByLabelText("回复内容"), { target: { value: "Sorry, we will replace it." } });
    fireEvent.click(screen.getByRole("button", { name: /^回\s*复$/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/501/reply"))?.body).toEqual({ content: "Sorry, we will replace it." }),
    );
    expect(screen.queryByRole("button", { name: /^通\s*过$/ })).toBeNull();
  });

  it("全部评价筛选、标注；作者身份、历史版本与举报；操作失败提示", async () => {
    const row = { ...review, status: "PUBLISHED", incentivized: true, authorRelation: "EMPLOYEE", reply: "Thanks" };
    const full = {
      ...detail,
      review: { ...row, rejectReason: "SPAM" },
      incentiveSource: "FREE_PRODUCT",
      images: [{ imageId: "902", status: "APPROVED", url: "https://cdn.example/1.jpg" }],
      followUp: { ...review, reviewId: "502", status: "PUBLISHED", content: "Later note" },
      revisions: [{ rating: 3, content: "Old text", itemId: "9", createdAt: "2026-11-01T10:00:00Z" }],
      moderations: [
        { stage: "MANUAL", result: "PASS", ruleCodes: [], reasonCode: "SPAM", operatorId: "7", createdAt: "2026-11-03T11:00:00Z" },
        { stage: "AUTO", result: "PASS", ruleCodes: ["LINK_AD"], createdAt: "2026-11-03T10:00:00Z" },
      ],
      reports: [{ reason: "OFFENSIVE", status: "DISMISSED", createdAt: "2026-11-02T10:00:00Z" }],
    };
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { path: "/api/admin/v1/customer-reviews/queue", body: { items: [], total: 0 } },
      { method: "POST", path: "/api/admin/v1/customer-reviews/501/author-relation", body: full },
      { method: "POST", path: "/api/admin/v1/customer-reviews/501/reply", status: 409, body: { code: "REVIEW_STATE_CONFLICT", message: "Conflict here" } },
      { path: "/api/admin/v1/customer-reviews/501", body: full },
      { path: "/api/admin/v1/customer-reviews", body: { items: [row], total: 1 } },
    );
    renderPage(<CustomerReviewsPage />);
    await screen.findByRole("tab", { name: "审核队列" });
    fireEvent.click(screen.getByRole("tab", { name: "全部评价" }));
    expect(await screen.findByText("激励评价")).toBeTruthy();
    expect(screen.getByText("已回复")).toBeTruthy();
    await pick("状态", "已发布");
    await pick("星级", "1 星");
    await pick("回复", "已回复");
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() =>
      expect(calls.some((c) => c.path.includes("status=PUBLISHED") && c.path.includes("star=1") && c.path.includes("replied=true"))).toBe(true),
    );

    fireEvent.click(await screen.findByText("501"));
    expect(await screen.findByText(/激励评价（FREE_PRODUCT）/)).toBeTruthy();
    expect(screen.getByText(/未通过原因：垃圾内容/)).toBeTruthy();
    expect(screen.getByText(/追评（已发布）：Later note/)).toBeTruthy();
    expect(screen.getByText("链接广告")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: /历史版本/ }));
    expect(await screen.findByText("Old text")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: /举报/ }));
    expect(await screen.findByText("OFFENSIVE")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("回复内容"), { target: { value: "New reply" } });
    fireEvent.click(screen.getByText("修改回复"));
    expect(await screen.findByText("Conflict here")).toBeTruthy();
    await pick("作者身份", "关联方");
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/501/author-relation"))?.body).toEqual({ relation: "AFFILIATE" }),
    );
  }, 20_000);
});
