import type { BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE, type Locale } from "@/i18n/config";
import type { Translator } from "@/i18n/types";
import { serverFetchPublic } from "./api";

type SiteSettingsResponse = BuyerComponents["schemas"]["SiteSettingsResponse"];

/** 法律页面上的运营主体与联系方式（sys_config site.legal.*，设计变更 iteration-4 #141）。 */
export interface LegalIdentity {
  entityName: string;
  contactEmail: string;
  /** 邮寄地址；未配置时为 undefined，页面改为“请通过邮箱联系”。 */
  address?: string;
  /** 中国站运营主体未配置（主体注册前，cn-#52）：实体名是站点字标的占位，联系页不显示“由某某运营”。 */
  entityPending?: boolean;
}

export interface SiteSettings {
  legalPages: boolean;
  ga4MeasurementId?: string;
  legal: LegalIdentity;
  /** 人机验证（Cloudflare Turnstile）公开站点 key；未启用为 undefined（设计变更 iteration-4 #300）。 */
  challengeSiteKey?: string;
  /** 同意层（后台“同意层”配置，变更 iteration-5 #531）：文案为空用内置文案。 */
  consent: ConsentBannerConfig;
  /** PostHog 浏览事件（平台 SPI K2；开关 analytics.posthog.browser）：未打开或配置不合法为 undefined，不发送。 */
  posthog?: { host: string; key: string };
  /** 站点参数（中国站 cn-#26）：币种、语言、业务日时区、国家；后端不可用时为美国站缺省值。 */
  site: SiteParams;
  /** 页脚备案与客服信息（sys_config site.icp-no 等，中国站必填，美国站留空不显示）。 */
  footer: SiteFooterInfo;
  /** 买家登录方式（站点参数 shop.auth.login-methods，cn-#27）：登录页只显示列出的方式；后端不可用时为美国站缺省。 */
  loginMethods: LoginMethod[];
  /** 微信内置浏览器里能否用微信登录（公众号已配置，cn-#121）：为 false 时登录页不显示“微信登录”。 */
  wechatBrowserLogin: boolean;
  /** 能否用支付宝登录（应用已配齐且开关已打开，cn-#122）：为 false 时登录页与账户页不显示。 */
  alipayLogin: boolean;
  /** 电脑浏览器能否用微信扫码登录（cn-#129）：开放平台网站应用已配齐。 */
  wechatWebLogin: boolean;
  /** 能否用指纹 / 面容登录（通行密钥，cn-#152）；设备是否支持另由浏览器判断。 */
  passkeyLogin: boolean;
  /** 全站顶部公告（CMS“顶部公告”当前生效的一条，变更 iteration-5 #1044）；没有或取不到设置时为 undefined，不显示公告条。 */
  announcement?: SiteAnnouncement;
}

/** 顶部公告：纯文本一行；链接可选，只会是站内路径或 https。 */
export interface SiteAnnouncement {
  text: string;
  link?: string;
}

/** 后端已校验过，这里再守一遍（设置接口经 CDN 缓存，前端不信任任何要渲染成 href 的值）。 */
export function parseAnnouncement(a: { text?: string | null; link?: string | null } | null | undefined): SiteAnnouncement | undefined {
  const t = typeof a?.text === "string" ? a.text.trim() : "";
  if (!t || t.length > 200) return undefined;
  const l = typeof a?.link === "string" ? a.link.trim() : "";
  const safe = (l.startsWith("/") && !l.startsWith("//") && !l.startsWith("/\\")) || /^https:\/\/./i.test(l);
  return safe ? { text: t, link: l } : { text: t };
}

export type LoginMethod = "email-otp" | "phone-otp" | "password" | "google" | "apple" | "wechat" | "alipay" | "passkey";

const LOGIN_METHODS: readonly LoginMethod[] = ["email-otp", "phone-otp", "password", "google", "apple", "wechat", "alipay", "passkey"];

export const DEFAULT_LOGIN_METHODS: LoginMethod[] = ["email-otp", "google", "apple"];

/** 只留认识的方式；为空时回落缺省（不让登录页一个入口都没有）。 */
export function parseLoginMethods(v: unknown): LoginMethod[] {
  if (!Array.isArray(v)) return DEFAULT_LOGIN_METHODS;
  const known = v.filter((m): m is LoginMethod => LOGIN_METHODS.includes(m as LoginMethod));
  return known.length ? known : DEFAULT_LOGIN_METHODS;
}

export interface SiteParams {
  currency: string;
  locale: string;
  businessZone: string;
  country: string;
  /** 站点缺省的无理由退货天数（售后配置 aftersale.return-window-days，与资格判定同源；中国站 C5-2b，cn-#51）：公告条与政策页按它显示。 */
  returnWindowDays: number;
  /** 价内含税（shop.site.tax-inclusive，中国站 cn-#37）：价格已含税、结算不另加税。 */
  taxInclusive: boolean;
  /** 页头与页脚字标（sys_config site.brand.wordmark 覆盖，否则站点身份的 settings.brand.wordmark）；没有时用内置 DEFAULT_WORDMARK（brand-logo）。 */
  brandWordmark?: string;
  /** 站点品牌名（站点身份的 settings.brand.name，用户 2026-12-17：品牌按业务身份配置）：文案里的 {siteBrand} 按它替换。 */
  brandName: string;
  /** 自提门店小地图的腾讯位置服务 key（sys_config site.map.tencent-key，cn-#151）；没有时不显示小地图。 */
  storeMapKey?: string;
}

export interface SiteFooterInfo {
  icpNo?: string;
  psbNo?: string;
  servicePhone?: string;
  serviceHours?: string;
  /** 营业执照统一社会信用代码（sys_config site.business-license.credit-code，cn-#62）；后端已校验格式。 */
  businessLicenseCreditCode?: string;
  /** 营业执照公示链接（https；sys_config site.business-license.url）。 */
  businessLicenseUrl?: string;
  /** 营业执照页的其余登载项（sys_config site.business-license.*，cn-#114）。 */
  businessLicenseCompanyType?: string;
  businessLicenseLegalRepresentative?: string;
  businessLicenseRegisteredCapital?: string;
}

const US_SITE_PARAMS: SiteParams = {
  currency: "USD",
  locale: "en-US",
  businessZone: "America/Los_Angeles",
  country: "US",
  returnWindowDays: 30,
  taxInclusive: false,
  brandName: "VS Goods",
};

const CN_SITE_PARAMS: SiteParams = {
  currency: "CNY",
  locale: "zh-CN",
  businessZone: "Asia/Shanghai",
  country: "CN",
  returnWindowDays: 7,
  taxInclusive: true,
  // 设置接口取不到（构建期预渲染、偶发失败）时中国站镜像也显示本站字标，不闪现 vsmall.cc（cn-trial 走查 #21）
  brandWordmark: "vsshop.cn",
  // 中国站品牌名随母语审校另定，与后端 application-cn.yml 的缺省一致
  brandName: "VS Mall",
};

/**
 * 站点参数缺省值，按构建期站点语言（SHOP_SITE_LOCALE）取：站点设置接口取不到或字段缺失时用。
 * 中国站镜像（zh-CN）回落中国站口径（人民币、上海时区、七天无理由、价内含税），
 * 不能回落美国值（C5-2a 走查：设置接口偶发失败时中国站页头出现“30 天无理由退货”）。
 */
export function defaultSiteParams(locale: Locale): SiteParams {
  return locale === "zh-CN" ? CN_SITE_PARAMS : US_SITE_PARAMS;
}

export const DEFAULT_SITE_PARAMS: SiteParams = defaultSiteParams(DEFAULT_LOCALE);

/**
 * 本镜像站点的业务日时区（美国站 America/Los_Angeles，中国站 Asia/Shanghai；cn-#2，变更 iteration-5 #919）：
 * 日期格式化函数的缺省时区，服务端与浏览器一致（不会水合不一致）。组件里拿得到运行时站点参数时传 useSiteParams().businessZone。
 */
export const SITE_BUSINESS_ZONE: string = DEFAULT_SITE_PARAMS.businessZone;

export interface ConsentBannerConfig {
  bannerEnabled: boolean;
  title?: string;
  body?: string;
  textVersion?: string;
}

export const DEFAULT_CONSENT_CONFIG: ConsentBannerConfig = { bannerEnabled: true };

/**
 * 内置默认值与迁移一致（后端未配置或不可用时兜底；联系邮箱按迁移 V202612229907 改为 support@vsgoods.com，2026-12-21 上线前法律预审）。
 * 实体为 Wyoming 注册的 VOYAGESEEK LLC（jack 2026-12-21 确认）。
 */
export const DEFAULT_LEGAL_IDENTITY: LegalIdentity = {
  entityName: "VoyageSeek LLC",
  contactEmail: "support@vsgoods.com",
  address: undefined,
};

/** 后端不可用时的默认值：法律页面关闭、不加载 GA4（失败一律按最保守处理）。 */
export const DEFAULT_SITE_SETTINGS: SiteSettings = {
  legalPages: false,
  ga4MeasurementId: undefined,
  // 中国站镜像取不到设置时不显示美国主体，按“主体待配置”处理（同 legalIdentity 的中国站分支）
  legal: DEFAULT_SITE_PARAMS.country === "CN" ? legalIdentity(true, undefined, undefined, undefined, undefined) : DEFAULT_LEGAL_IDENTITY,
  consent: DEFAULT_CONSENT_CONFIG,
  site: DEFAULT_SITE_PARAMS,
  footer: {},
  loginMethods: DEFAULT_LOGIN_METHODS,
  wechatBrowserLogin: false,
  alipayLogin: false,
  wechatWebLogin: false,
  passkeyLogin: false,
};

const EMAIL = /^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\.[A-Za-z]{2,24}$/;

function text(v: unknown): string | undefined {
  if (typeof v !== "string") return undefined;
  const t = v.trim();
  return t && t.length <= 200 ? t : undefined;
}

/** 各提供方的站点 key 格式（会进脚本参数，格式不对按未启用处理）；阿里云为“身份标:场景 ID”（cn-#98）。 */
const CHALLENGE_KEY_FORMATS: Record<string, RegExp> = {
  TURNSTILE: /^[A-Za-z0-9_-]{8,64}$/,
  ALIYUN_CAPTCHA: /^[A-Za-z0-9_-]{1,32}:[A-Za-z0-9_-]{1,32}$/,
};

export function challengeSiteKey(provider: unknown, key: unknown): string | undefined {
  if (typeof provider !== "string" || typeof key !== "string") return undefined;
  return CHALLENGE_KEY_FORMATS[provider]?.test(key) ? key : undefined;
}

/**
 * 买家站运行时设置（GET /api/buyer/v1/site/settings，服务端经内网读取、缓存 60 秒）：
 * 同一镜像跑多个环境，开关、GA4 衡量 ID 与法律主体信息不在构建时固化（设计变更 iteration-4 #80、#82、#141）。
 */
export async function getSiteSettings(): Promise<SiteSettings> {
  try {
    const s = await serverFetchPublic<SiteSettingsResponse>(
      "/api/buyer/v1/site/settings",
      { next: { revalidate: 60 } },
    );
    const email = text(s?.legalContactEmail);
    return {
      legalPages: s?.legalPages === true,
      ga4MeasurementId: s?.ga4MeasurementId && /^G-[A-Z0-9]{4,20}$/.test(s.ga4MeasurementId) ? s.ga4MeasurementId : undefined,
      legal: legalIdentity(s?.country === "CN", text(s?.legalEntityName), email && EMAIL.test(email) ? email : undefined, text(s?.legalAddress), text(s?.brandWordmark)),
      challengeSiteKey: challengeSiteKey(s?.challengeProvider, s?.challengeSiteKey),
      consent: {
        bannerEnabled: s?.consentBannerEnabled !== false,
        title: text(s?.consentTitle),
        body: typeof s?.consentBody === "string" && s.consentBody.trim() && s.consentBody.length <= 1500 ? s.consentBody.trim() : undefined,
        textVersion: typeof s?.consentTextVersion === "string" ? s.consentTextVersion : undefined,
      },
      posthog: posthogConfig(s?.posthogHost, s?.posthogKey),
      site: {
        currency: s?.currency && /^[A-Z]{3}$/.test(s.currency) ? s.currency : DEFAULT_SITE_PARAMS.currency,
        locale: text(s?.locale) ?? DEFAULT_SITE_PARAMS.locale,
        businessZone: text(s?.businessZone) ?? DEFAULT_SITE_PARAMS.businessZone,
        country: s?.country && /^[A-Z]{2}$/.test(s.country) ? s.country : DEFAULT_SITE_PARAMS.country,
        returnWindowDays:
          Number.isInteger(s?.returnWindowDays) && s!.returnWindowDays! > 0 && s!.returnWindowDays! <= 365
            ? s!.returnWindowDays!
            : DEFAULT_SITE_PARAMS.returnWindowDays,
        taxInclusive: typeof s?.taxInclusive === "boolean" ? s.taxInclusive : DEFAULT_SITE_PARAMS.taxInclusive,
        brandWordmark: text(s?.brandWordmark) ?? DEFAULT_SITE_PARAMS.brandWordmark,
        brandName: text(s?.brandName) ?? DEFAULT_SITE_PARAMS.brandName,
        storeMapKey: s?.storeMapKey && /^[A-Z0-9]{5}(-[A-Z0-9]{5}){5}$/.test(s.storeMapKey) ? s.storeMapKey : undefined,
      },
      footer: {
        icpNo: text(s?.icpNo),
        psbNo: text(s?.psbNo),
        servicePhone: text(s?.servicePhone),
        serviceHours: text(s?.serviceHours),
        businessLicenseCreditCode: text(s?.businessLicenseCreditCode),
        businessLicenseUrl:
          typeof s?.businessLicenseUrl === "string" && /^https:\/\//.test(s.businessLicenseUrl.trim()) ? s.businessLicenseUrl.trim() : undefined,
        businessLicenseCompanyType: text(s?.businessLicenseCompanyType),
        businessLicenseLegalRepresentative: text(s?.businessLicenseLegalRepresentative),
        businessLicenseRegisteredCapital: text(s?.businessLicenseRegisteredCapital),
      },
      loginMethods: parseLoginMethods(s?.loginMethods),
      wechatBrowserLogin: s?.wechatBrowserLogin === true,
      alipayLogin: s?.alipayLogin === true,
      wechatWebLogin: s?.wechatWebLogin === true,
      passkeyLogin: s?.passkeyLogin === true,
      announcement: parseAnnouncement(s?.announcement),
    };
  } catch {
    return DEFAULT_SITE_SETTINGS;
  }
}

/**
 * 运营主体（C5-2c，cn-#52）：美国站未配置时回落内置的美国主体；中国站不回落（主体注册前库里为空），
 * 实体名用站点字标、联系邮箱留空（ContactEmail 改为链到联系页）。
 */
export function legalIdentity(
  chinaSite: boolean,
  entityName: string | undefined,
  contactEmail: string | undefined,
  address: string | undefined,
  brandWordmark: string | undefined,
): LegalIdentity {
  if (chinaSite) {
    return {
      entityName: entityName ?? brandWordmark ?? "",
      contactEmail: contactEmail ?? "",
      address,
      ...(entityName ? {} : { entityPending: true }),
    };
  }
  return {
    entityName: entityName ?? DEFAULT_LEGAL_IDENTITY.entityName,
    contactEmail: contactEmail ?? DEFAULT_LEGAL_IDENTITY.contactEmail,
    address,
  };
}

/** PostHog 配置：host 为 http(s) 源（不带路径），key 为非空的公开项目 key；否则不发送。 */
export function posthogConfig(host: unknown, key: unknown): { host: string; key: string } | undefined {
  if (typeof host !== "string" || typeof key !== "string") return undefined;
  const k = key.trim();
  if (!/^[A-Za-z0-9_-]{8,128}$/.test(k)) return undefined;
  try {
    const u = new URL(host.trim());
    if ((u.protocol !== "https:" && u.protocol !== "http:") || u.username || u.password) return undefined;
    return { host: u.origin, key: k };
  } catch {
    return undefined;
  }
}

type FreeShippingResponse = BuyerComponents["schemas"]["FreeShippingResponse"];

/** 全店满额包邮（变更 iteration-5 #625）：只有生效的全店包邮活动才有值。 */
export interface StoreFreeShipping {
  threshold: { amount: string; currency: string };
  /** 只适用于标准配送（活动的 shippingMethods 只有 STANDARD）。 */
  standardOnly: boolean;
}

/**
 * 全店满额包邮门槛（GET /api/buyer/v1/site/free-shipping，服务端经内网读取、缓存 60 秒）：公告条、首页保障条、详情页购买区共用。
 * 取不到或没有生效活动时返回 null，页面不显示包邮文案（不写死门槛）。是否真的包邮以结算计价为准。
 */
export async function getStoreFreeShipping(): Promise<StoreFreeShipping | null> {
  try {
    const r = await serverFetchPublic<FreeShippingResponse>("/api/buyer/v1/site/free-shipping", { next: { revalidate: 60 } });
    return parseFreeShipping(r);
  } catch {
    return null;
  }
}

/** 门槛金额的展示：整数美元不带分（“$75”），否则两位小数（“$74.50”）。 */
export function freeShippingAmount(fs: StoreFreeShipping, locale: string = DEFAULT_LOCALE): string {
  const whole = /^\d+(\.0{1,2})?$/.test(fs.threshold.amount);
  return new Intl.NumberFormat(locale, {
    style: "currency",
    currency: fs.threshold.currency,
    minimumFractionDigits: whole ? 0 : 2,
    maximumFractionDigits: whole ? 0 : 2,
  }).format(fs.threshold.amount as unknown as number);
}

/** 包邮文案（公告条、首页保障条、详情页共用一处）：“Free standard shipping on orders $75+”；门槛为 0 时 “… on every order”。 */
export function freeShippingText(fs: StoreFreeShipping, t: Translator<"lib.site">): string {
  if (Number(fs.threshold.amount) <= 0) return fs.standardOnly ? t("freeStandardShippingAll") : t("freeShippingAll");
  const amount = freeShippingAmount(fs);
  return fs.standardOnly ? t("freeStandardShipping", { amount }) : t("freeShipping", { amount });
}

/** 短标题（首页保障条）：“Free shipping $75+”。 */
export function freeShippingTitle(fs: StoreFreeShipping, t: Translator<"lib.site">): string {
  return Number(fs.threshold.amount) <= 0 ? t("freeShippingShortAll") : t("freeShippingShort", { amount: freeShippingAmount(fs) });
}

export function parseFreeShipping(r: FreeShippingResponse | null | undefined): StoreFreeShipping | null {
  const amount = r?.threshold?.amount;
  if (!r?.active || !amount || !/^\d{1,7}(\.\d{1,2})?$/.test(amount)) return null;
  const methods = r.shippingMethods ?? [];
  return {
    threshold: { amount, currency: r.threshold?.currency ?? "USD" },
    standardOnly: methods.length > 0 && methods.every((m) => m === "STANDARD"),
  };
}

/**
 * 现在有没有可领的券（GET /api/buyer/v1/coupons/claimable，公开接口，缓存 60 秒）：页脚“领券中心”入口没有券时不显示
 * （买家视角 review 2026-12-19：点进去是空页，cn-#86）。查询失败按“有”处理，不因为一次失败把入口藏掉。
 */
export async function hasClaimableCoupons(): Promise<boolean> {
  try {
    const list = await serverFetchPublic<unknown[]>("/api/buyer/v1/coupons/claimable", { next: { revalidate: 60 } });
    return !Array.isArray(list) || list.length > 0;
  } catch {
    return true;
  }
}
