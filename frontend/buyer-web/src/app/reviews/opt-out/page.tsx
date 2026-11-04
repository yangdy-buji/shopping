import type { Metadata } from "next";
import { ReviewEmailOptOut } from "@/components/review/opt-out";

export const metadata: Metadata = { title: "Review request emails", robots: { index: false } };

/** 邀评邮件“不再邀请评价”一键链接的落地页（免登录，签名令牌；迭代 5 切片 5B）。 */
export default async function ReviewOptOutPage({ searchParams }: { searchParams: Promise<{ token?: string | string[] }> }) {
  const { token } = await searchParams;
  return (
    <div className="mx-auto max-w-xl">
      <ReviewEmailOptOut token={typeof token === "string" ? token : ""} />
    </div>
  );
}
