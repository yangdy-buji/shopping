import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { HomeFloors } from "@/components/catalog/home-floors";
import { JsonLd, websiteJsonLd } from "@/components/seo/json-ld";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, type Floor } from "@/lib/catalog";

/** 首页：CMS 楼层（渲染与缓存：ISR，CDN 60 秒，见买家端前端架构 §2）。接口不可用时降级为空态，不让页面失败。 */
export const revalidate = 60;

export default async function HomePage() {
  let floors: Floor[] = [];
  try {
    floors = (await catalogApi.home()).floors ?? [];
  } catch {
    floors = [];
  }
  return (
    <section aria-labelledby="home-title" className="space-y-6">
      <JsonLd data={websiteJsonLd()} />
      <h1 id="home-title" className="text-2xl font-semibold">
        Welcome
      </h1>
      {floors.length > 0 ? (
        <HomeFloors floors={floors} />
      ) : (
        <>
          <EmptyState
            title="New arrivals are on the way"
            description="Browse our categories or search for what you need."
            action={{ label: "Browse categories", href: "/c" }}
          />
          <RecentlyViewedFloor />
        </>
      )}
    </section>
  );
}
