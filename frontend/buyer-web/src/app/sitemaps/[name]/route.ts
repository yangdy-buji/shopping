import { sitemapResponse } from "@/lib/sitemap";

export const dynamic = "force-dynamic";

/** next.config 把 /sitemap-{name}.xml 重写到这里：子 sitemap 要在根路径（协议：只能收录所在路径之下的 URL）。 */
export async function GET(_: Request, { params }: { params: Promise<{ name: string }> }) {
  const { name } = await params;
  return sitemapResponse(name);
}
