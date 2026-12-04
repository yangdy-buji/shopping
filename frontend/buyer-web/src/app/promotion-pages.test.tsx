import { cleanup, render, screen } from "@testing-library/react";
import { ApiError } from "@yuanyuan/api-client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { serverFetchPublic } from "@/lib/api";
import PromotionPage, { generateMetadata } from "./promotions/[id]/page";

/** 活动详情页（C4-2c，cn-#45）：按 id 取公开接口（缓存 60 秒）；非数字 id 与接口 404 为 404 页，其他错误抛出。 */
vi.mock("@/lib/api", () => ({ serverFetchPublic: vi.fn() }));
vi.mock("next/navigation", () => ({
  notFound: () => {
    throw new Error("NEXT_NOT_FOUND");
  },
}));
const fetchPublic = vi.mocked(serverFetchPublic);
const props = (id: string) => ({ params: Promise.resolve({ id }) });

afterEach(() => {
  cleanup();
  fetchPublic.mockReset();
});

describe("活动详情页", () => {
  it("渲染活动并以活动说明为标题", async () => {
    fetchPublic.mockResolvedValue({
      promotionId: "5",
      label: "Save $5 on $50+",
      startAt: "2026-12-01T08:00:00Z",
      scope: { allItems: true },
    } as never);
    render(await PromotionPage(props("5")));
    expect(screen.getByRole("heading", { level: 1 }).textContent).toBe(
      "Save $5 on $50+",
    );
    expect(fetchPublic).toHaveBeenCalledWith("/api/buyer/v1/promotions/5", {
      next: { revalidate: 60 },
    });
    expect((await generateMetadata(props("5"))).title).toBe("Save $5 on $50+");
  });

  it("没有说明时用通用标题", async () => {
    fetchPublic.mockResolvedValue({ promotionId: "5" } as never);
    expect((await generateMetadata(props("5"))).title).toBe("Promotion");
  });

  it("非数字 id 不请求接口；接口 404 为 404 页；其他错误抛出", async () => {
    await expect(PromotionPage(props("abc"))).rejects.toThrow("NEXT_NOT_FOUND");
    expect(fetchPublic).not.toHaveBeenCalled();
    fetchPublic.mockRejectedValue(
      new ApiError(404, {
        code: "PROMO_PROMOTION_NOT_FOUND",
        message: "Not found",
      }),
    );
    await expect(PromotionPage(props("7"))).rejects.toThrow("NEXT_NOT_FOUND");
    fetchPublic.mockRejectedValue(new Error("backend down"));
    await expect(PromotionPage(props("7"))).rejects.toThrow("backend down");
  });
});
