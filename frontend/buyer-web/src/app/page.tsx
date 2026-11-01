import { EmptyState } from "@/components/ui/states";

/** 首页（迭代 1 接入 CMS 楼层；渲染与缓存：ISR，CDN 60 秒，见买家端前端架构 §2）。 */
export const revalidate = 60;

export default function HomePage() {
  return (
    <section aria-labelledby="home-title" className="space-y-6">
      <h1 id="home-title" className="text-2xl font-semibold">
        Welcome
      </h1>
      <EmptyState title="Products are coming soon" description="Our catalog launches in the next release." />
    </section>
  );
}
