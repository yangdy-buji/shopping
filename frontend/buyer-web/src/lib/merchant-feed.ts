/** 只发布这一个文件（Google Merchant Center 定期抓取，平台 SPI 计划 K4）；其余名字直接 404，不拼进后端路径。 */
const FILE_NAME = /^google-merchant\.xml$/;

/**
 * 从后端取商品 feed 并原样返回（与 sitemap 同一回源方式，见 lib/sitemap.ts）。
 * 开关关闭或尚未生成时后端 404；后端不可用时 503（Merchant Center 会按抓取计划重试）。
 */
export async function merchantFeedResponse(name: string): Promise<Response> {
  if (!FILE_NAME.test(name)) return new Response(null, { status: 404 });
  const baseUrl = process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  try {
    const res = await fetch(`${baseUrl}/api/buyer/v1/catalog/feeds/${name}`, { cache: "no-store" });
    if (res.status === 404) return new Response(null, { status: 404 });
    if (!res.ok) return new Response(null, { status: 503 });
    return new Response(await res.arrayBuffer(), {
      headers: { "Content-Type": "application/xml; charset=utf-8", "Cache-Control": "public, max-age=0, s-maxage=3600" },
    });
  } catch {
    return new Response(null, { status: 503 });
  }
}
