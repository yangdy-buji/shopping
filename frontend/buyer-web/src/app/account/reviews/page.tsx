import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { MyReviews } from "@/components/review/my-reviews";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.account.reviews");
  return { title: t("metaTitle"), robots: { index: false } };
}

/** 待评价与我的评价（邀评邮件落地页，?order= 时该单的商品排在前面，登录跳转后保留；迭代 5 切片 5B）。 */
export default async function MyReviewsPage({ searchParams }: { searchParams: Promise<{ order?: string | string[] }> }) {
  const { order: raw } = await searchParams;
  const order = typeof raw === "string" && /^[A-Za-z0-9_-]{1,40}$/.test(raw) ? raw : undefined;
  const next = order ? `/account/reviews?order=${encodeURIComponent(order)}` : "/account/reviews";
  return (
    <RequireBuyer next={next}>
      <div className="mx-auto max-w-3xl">
        <MyReviews order={order} />
      </div>
    </RequireBuyer>
  );
}
