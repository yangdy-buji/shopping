import type { Metadata } from "next";
import { RecallNoticeView } from "@/components/recall/recall-views";
import { getTranslations } from "next-intl/server";

/** 召回公告详情（公开）+ 登录买家受影响的商品与领取补救；召回邮件与站内信的链接落到这里（变更 iteration-5 #71、#72）。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.recalls.recallNo");
  return { title: t("metaTitle") };
}
export const dynamic = "force-dynamic";

export default async function RecallNoticePage({ params }: { params: Promise<{ recallNo: string }> }) {
  const { recallNo } = await params;
  return <RecallNoticeView recallNo={recallNo} />;
}
