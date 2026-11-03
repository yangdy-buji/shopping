import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyReviews } from "@/components/review/my-reviews";

export const metadata: Metadata = { title: "Your reviews", robots: { index: false } };

/** 待评价与我的评价（邀评邮件落地页，?order= 时该单的商品排在前面；迭代 5 切片 5B）。 */
export default async function MyReviewsPage({ searchParams }: { searchParams: Promise<{ order?: string | string[] }> }) {
  const { order } = await searchParams;
  return (
    <RequireBuyer next="/account/reviews">
      <div className="mx-auto max-w-3xl">
        <MyReviews order={typeof order === "string" ? order : undefined} />
      </div>
    </RequireBuyer>
  );
}
