import type { BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type SiteSettingsResponse = BuyerComponents["schemas"]["SiteSettingsResponse"];
export interface SiteSettings {
  legalPages: boolean;
  ga4MeasurementId?: string;
}

/** 后端不可用时的默认值：法律页面关闭、不加载 GA4（失败一律按最保守处理）。 */
export const DEFAULT_SITE_SETTINGS: SiteSettings = { legalPages: false, ga4MeasurementId: undefined };

/**
 * 买家站运行时设置（GET /api/buyer/v1/site/settings，服务端经内网读取、缓存 60 秒）：
 * 同一镜像跑多个环境，开关与 GA4 衡量 ID 不在构建时固化（设计变更 iteration-4 #80、#82）。
 */
export async function getSiteSettings(): Promise<SiteSettings> {
  try {
    const s = await serverFetchPublic<SiteSettingsResponse>("/api/buyer/v1/site/settings", { next: { revalidate: 60 } });
    return {
      legalPages: s?.legalPages === true,
      ga4MeasurementId: s?.ga4MeasurementId && /^G-[A-Z0-9]{4,20}$/.test(s.ga4MeasurementId) ? s.ga4MeasurementId : undefined,
    };
  } catch {
    return DEFAULT_SITE_SETTINGS;
  }
}
