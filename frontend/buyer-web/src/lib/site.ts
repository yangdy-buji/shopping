import type { BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type SiteSettingsResponse = BuyerComponents["schemas"]["SiteSettingsResponse"];

/** 法律页面上的运营主体与联系方式（sys_config site.legal.*，设计变更 iteration-4 #141）。 */
export interface LegalIdentity {
  entityName: string;
  contactEmail: string;
  /** 邮寄地址；未配置时为 undefined，页面改为“请通过邮箱联系”。 */
  address?: string;
}

export interface SiteSettings {
  legalPages: boolean;
  ga4MeasurementId?: string;
  legal: LegalIdentity;
  /** 人机验证（Cloudflare Turnstile）公开站点 key；未启用为 undefined（设计变更 iteration-4 #300）。 */
  challengeSiteKey?: string;
  /** 同意层（后台“同意层”配置，变更 iteration-5 #531）：文案为空用内置文案。 */
  consent: ConsentBannerConfig;
}

export interface ConsentBannerConfig {
  bannerEnabled: boolean;
  title?: string;
  body?: string;
  textVersion?: string;
}

export const DEFAULT_CONSENT_CONFIG: ConsentBannerConfig = { bannerEnabled: true };

/**
 * 内置默认值与迁移 V202612217201 一致（后端未配置或不可用时兜底）。
 * 实体名依据告警邮箱域名 voyageseekllc.com 推断，须用户确认（docs/legal/review-checklist.md）。
 */
export const DEFAULT_LEGAL_IDENTITY: LegalIdentity = {
  entityName: "VoyageSeek LLC",
  contactEmail: "support@voyageseekllc.com",
  address: undefined,
};

/** 后端不可用时的默认值：法律页面关闭、不加载 GA4（失败一律按最保守处理）。 */
export const DEFAULT_SITE_SETTINGS: SiteSettings = {
  legalPages: false,
  ga4MeasurementId: undefined,
  legal: DEFAULT_LEGAL_IDENTITY,
  consent: DEFAULT_CONSENT_CONFIG,
};

const EMAIL = /^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\.[A-Za-z]{2,24}$/;

function text(v: unknown): string | undefined {
  if (typeof v !== "string") return undefined;
  const t = v.trim();
  return t && t.length <= 200 ? t : undefined;
}

/**
 * 买家站运行时设置（GET /api/buyer/v1/site/settings，服务端经内网读取、缓存 60 秒）：
 * 同一镜像跑多个环境，开关、GA4 衡量 ID 与法律主体信息不在构建时固化（设计变更 iteration-4 #80、#82、#141）。
 */
export async function getSiteSettings(): Promise<SiteSettings> {
  try {
    const s = await serverFetchPublic<SiteSettingsResponse>("/api/buyer/v1/site/settings", { next: { revalidate: 60 } });
    const email = text(s?.legalContactEmail);
    return {
      legalPages: s?.legalPages === true,
      ga4MeasurementId: s?.ga4MeasurementId && /^G-[A-Z0-9]{4,20}$/.test(s.ga4MeasurementId) ? s.ga4MeasurementId : undefined,
      legal: {
        entityName: text(s?.legalEntityName) ?? DEFAULT_LEGAL_IDENTITY.entityName,
        contactEmail: email && EMAIL.test(email) ? email : DEFAULT_LEGAL_IDENTITY.contactEmail,
        address: text(s?.legalAddress),
      },
      challengeSiteKey:
        s?.challengeProvider === "TURNSTILE" && typeof s?.challengeSiteKey === "string" && /^[A-Za-z0-9_-]{8,64}$/.test(s.challengeSiteKey)
          ? s.challengeSiteKey
          : undefined,
      consent: {
        bannerEnabled: s?.consentBannerEnabled !== false,
        title: text(s?.consentTitle),
        body: typeof s?.consentBody === "string" && s.consentBody.trim() && s.consentBody.length <= 1500 ? s.consentBody.trim() : undefined,
        textVersion: typeof s?.consentTextVersion === "string" ? s.consentTextVersion : undefined,
      },
    };
  } catch {
    return DEFAULT_SITE_SETTINGS;
  }
}
