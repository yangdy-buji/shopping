import { ApiError, type BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type S = BuyerComponents["schemas"];
export type BioPageData = S["BioPageResponse"];
export type BioEntry = S["BioEntry"];

/** 后端与 CDN 都缓存 5 分钟（流量洪峰避坑，平台 SPI 计划 G4；后端 s-maxage=300）。 */
export const BIO_REVALIDATE_SECONDS = 300;

/**
 * link-in-bio 页数据（公开；Instagram / TikTok 主页链接指向 /bio）。条目链接是后端给的追踪短链（go.{基础域名}/{码}），点击计数在分析模块；
 * 后端不可用时返回 null（页面显示空状态，不报错）。
 */
export async function fetchBio(handle?: string): Promise<BioPageData | null> {
  const path = handle ? `/api/buyer/v1/growth/bio/${encodeURIComponent(handle)}` : "/api/buyer/v1/growth/bio";
  try {
    return await serverFetchPublic<BioPageData>(path, { next: { revalidate: BIO_REVALIDATE_SECONDS, tags: ["growth:bio"] } });
  } catch {
    return null;
  }
}

/**
 * 按账号名的 link-in-bio 页：账号不存在（后端 404）时返回 "notFound"，页面据此出 404；后端不可用时与 fetchBio 相同返回 null（空状态）。
 */
export async function fetchBioByHandle(handle: string): Promise<BioPageData | null | "notFound"> {
  try {
    return await serverFetchPublic<BioPageData>(`/api/buyer/v1/growth/bio/${encodeURIComponent(handle)}`, {
      next: { revalidate: BIO_REVALIDATE_SECONDS, tags: ["growth:bio"] },
    });
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return "notFound";
    return null;
  }
}

/** 页面有缓存：渲染时再按下线时间过滤一次；只保留 http(s) 链接。 */
export function liveEntries(page: BioPageData | null, now: Date = new Date()): BioEntry[] {
  return (page?.entries ?? []).filter((e) => {
    if (!e.url || !/^https?:\/\//.test(e.url)) return false;
    return !e.endsAt || new Date(e.endsAt).getTime() > now.getTime();
  });
}
