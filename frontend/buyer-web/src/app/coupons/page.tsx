import type { Metadata } from "next";
import { ClaimableCoupons } from "@/components/promotion/coupons";
import { useTranslations } from "next-intl";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.coupons");
  return { title: t("metaTitle"), description: t("metaDescription") };
}

/** 领券中心（买家端“领券”）：游客可浏览，领取需登录。 */
export default function CouponCenterPage() {
  const t = useTranslations("page.coupons");
  return (
    <div className="mx-auto max-w-3xl space-y-6">
      <h1 className="text-2xl font-semibold">{t("couponCenter")}</h1>
      <ClaimableCoupons />
    </div>
  );
}
