import { sitemapResponse } from "@/lib/sitemap";

export const dynamic = "force-dynamic";

/** /sitemap.xml：索引文件，由后端读对象存储（切片 U2）。 */
export function GET() {
  return sitemapResponse("index");
}
