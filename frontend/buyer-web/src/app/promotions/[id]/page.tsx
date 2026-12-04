import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { ApiError } from "@yuanyuan/api-client";
import { getTranslations } from "next-intl/server";
import {
  PromotionDetailView,
  type PromotionDetail,
} from "@/components/promotion/promotion-detail";
import { serverFetchPublic } from "@/lib/api";

type Props = { params: Promise<{ id: string }> };

/** 活动详情页（C4-2c，cn-#45）：公开、缓存 60 秒（与接口 CDN 一致）；活动未生效或不存在为 404。 */
async function load({ params }: Props): Promise<PromotionDetail> {
  const { id } = await params;
  if (!/^\d+$/.test(id)) notFound();
  try {
    return await serverFetchPublic<PromotionDetail>(
      `/api/buyer/v1/promotions/${id}`,
      { next: { revalidate: 60 } },
    );
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) notFound();
    throw e;
  }
}

export async function generateMetadata(props: Props): Promise<Metadata> {
  const promotion = await load(props);
  const t = await getTranslations("page.promotions");
  return { title: promotion.label ?? t("metaTitle") };
}

export default async function PromotionPage(props: Props) {
  const promotion = await load(props);
  return (
    <div className="mx-auto max-w-3xl">
      <PromotionDetailView promotion={promotion} />
    </div>
  );
}
