import type { MetadataRoute } from "next";
import { siteUrl } from "@/components/seo/json-ld";

// 同一镜像部署到各环境：不能在构建时定型，否则 Sitemap 行是构建机的 SITE_URL
export const dynamic = "force-dynamic";

/** robots.txt（买家端前端架构 §7）：动态生成是因为 Sitemap 行要写站点绝对地址（SITE_URL 按环境不同）。 */
export default function robots(): MetadataRoute.Robots {
  return {
    rules: { userAgent: "*", disallow: ["/checkout", "/cart", "/account", "/orders"] },
    sitemap: `${siteUrl()}/sitemap.xml`,
  };
}
