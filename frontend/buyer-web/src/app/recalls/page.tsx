import type { Metadata } from "next";
import { RecallList } from "@/components/recall/recall-views";
import { getTranslations } from "next-intl/server";

/** 召回公告列表（公开；变更 iteration-5 #72）。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.recalls");
  return {
    title: t("metaTitle"),
    description: t("metaDescription"),
  };
}
export const dynamic = "force-dynamic";

export default function RecallsPage() {
  return <RecallList />;
}
