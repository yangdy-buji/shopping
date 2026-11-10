import type { Metadata } from "next";
import { Unsubscribe } from "@/components/account/unsubscribe";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.unsubscribe");
  return { title: t("metaTitle"), robots: { index: false } };
}

/** 邮件退订落地页（免登录，签名令牌；迭代 6 切片 6B）。 */
export default async function UnsubscribePage({ searchParams }: { searchParams: Promise<{ token?: string | string[] }> }) {
  const { token } = await searchParams;
  return (
    <div className="mx-auto max-w-xl">
      <Unsubscribe token={typeof token === "string" ? token : ""} />
    </div>
  );
}
