import { DEFAULT_LOCALE, type Locale } from "@/i18n/config";

/**
 * 商品卡片图框比例：中国站商品图都是 1:1，用正方形，不裁掉左右；美国站 4:5（cn-#112）。
 * 商品卡是服务端、客户端都用的组件，按构建期站点语言取，不逐层传站点参数。
 */
export function cardAspect(locale: Locale): string {
  return locale === "zh-CN" ? "aspect-square" : "aspect-[4/5]";
}

export const CARD_ASPECT = cardAspect(DEFAULT_LOCALE);

/** 构建的是不是中国站：商品卡据此换样式（cn-#113）。 */
export const CHINA_SITE = DEFAULT_LOCALE === "zh-CN";
