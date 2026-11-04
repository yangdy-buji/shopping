const FILE_NAME = /^(index|categories|pages|products-\d{1,4})$/;

/**
 * 从后端取 sitemap 文件并原样返回（Docker 阶段没有 CDN；AWS 阶段由 CDN 回源到同一路径或直接指向对象存储）。
 * 后端不可用时 503（搜索引擎会稍后重试），不存在时 404。
 */
export async function sitemapResponse(name: string): Promise<Response> {
  if (!FILE_NAME.test(name)) return new Response(null, { status: 404 });
  const baseUrl = process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  try {
    const res = await fetch(`${baseUrl}/api/buyer/v1/catalog/sitemaps/${name}`, { cache: "no-store" });
    if (res.status === 404) return new Response(null, { status: 404 });
    if (!res.ok) return new Response(null, { status: 503 });
    return new Response(await res.arrayBuffer(), {
      headers: { "Content-Type": "application/xml; charset=utf-8", "Cache-Control": "public, max-age=0, s-maxage=3600" },
    });
  } catch {
    return new Response(null, { status: 503 });
  }
}
