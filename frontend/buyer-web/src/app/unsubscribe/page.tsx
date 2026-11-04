import type { Metadata } from "next";
import { Unsubscribe } from "@/components/account/unsubscribe";

export const metadata: Metadata = { title: "Unsubscribe", robots: { index: false } };

/** 邮件退订落地页（免登录，签名令牌；迭代 6 切片 6B）。 */
export default async function UnsubscribePage({ searchParams }: { searchParams: Promise<{ token?: string | string[] }> }) {
  const { token } = await searchParams;
  return (
    <div className="mx-auto max-w-xl">
      <Unsubscribe token={typeof token === "string" ? token : ""} />
    </div>
  );
}
