import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { HomeFloors } from "@/components/catalog/home-floors";
import { JsonLd, websiteJsonLd } from "@/components/seo/json-ld";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, type Floor } from "@/lib/catalog";
import { getTranslations } from "next-intl/server";
import { ScopedMessages } from "@/i18n/scoped-messages";

/** 首页：CMS 楼层（渲染与缓存：ISR，CDN 60 秒，见买家端前端架构 §2）。接口不可用时降级为空态，不让页面失败。 */
export const revalidate = 60;

export default async function HomePage() {
  const t = await getTranslations("page.home");
  let floors: Floor[] = [];
  try {
    floors = (await catalogApi.home()).floors ?? [];
  } catch {
    floors = [];
  }
  return (
    <ScopedMessages route="home">
    <section aria-labelledby="home-title" className="space-y-6">
      <JsonLd data={websiteJsonLd()} />
      <h1 id="home-title" className="text-2xl font-semibold">{t("welcome")}</h1>
      {floors.length > 0 ? (
        <HomeFloors floors={floors} />
      ) : (
        <>
          <EmptyState
            title={t("newArrivalsAreOnThe")}
            description={t("browseOurCategoriesOrSearch")}
            action={{ label: t("browseCategories"), href: "/c" }}
          />
          <RecentlyViewedFloor />
        </>
      )}
    </section>
    </ScopedMessages>
  );
}
