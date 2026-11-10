import { createHash, timingSafeEqual } from "node:crypto";
import { revalidateTag } from "next/cache";
import { NextResponse } from "next/server";

/**
 * 内容发布即失效（变更 iteration-5 #526）：后端收到 CmsPagePublished 后调用，按标签失效帮助页与政策页的数据缓存。
 * 只在内网用：网关对公网屏蔽 /api/internal/（deploy/docker/nginx），这里再校验共享密钥（常量时间比较）；没配密钥时整个接口当作不存在。
 * 只接受 cms:help、cms:help:{slug}、cms:policy:{slug}，密钥泄露也只能让这些页面多回源一次。
 */
const TAG = /^cms:(help|policy)(:[a-z0-9-]{1,128})?$/;
const MAX_TAGS = 10;

const digest = (s: string) => createHash("sha256").update(s).digest();

function authorized(given: string | null, secret: string): boolean {
  return given !== null && timingSafeEqual(digest(given), digest(secret));
}

export async function POST(request: Request) {
  const secret = process.env.REVALIDATE_SECRET;
  if (!secret) return new NextResponse(null, { status: 404 });
  if (!authorized(request.headers.get("x-revalidate-secret"), secret)) return new NextResponse(null, { status: 401 });
  let tags: unknown;
  try {
    tags = ((await request.json()) as { tags?: unknown }).tags;
  } catch {
    return new NextResponse(null, { status: 400 });
  }
  if (!Array.isArray(tags) || !tags.length || tags.length > MAX_TAGS || !tags.every((t) => typeof t === "string" && TAG.test(t))) {
    return new NextResponse(null, { status: 400 });
  }
  // expire: 0 = 立即过期，下一次请求回源（默认的 stale-while-revalidate 会先给旧内容）
  for (const tag of tags as string[]) revalidateTag(tag, { expire: 0 });
  return NextResponse.json({ revalidated: tags.length });
}
