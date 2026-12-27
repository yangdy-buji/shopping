"use client";

import { createContext, useContext, type ComponentPropsWithoutRef, type ReactNode } from "react";
import { variantSources, type VariantWidth } from "@/lib/image-variant";

const VariantBasesContext = createContext<readonly string[]>([]);

/** 小图服务的公开前缀（运行时环境变量）由根布局下发；没有包 Provider（组件测试）时用原图。 */
export function ImageVariantProvider({ bases, children }: { bases: readonly string[]; children: ReactNode }) {
  return <VariantBasesContext.Provider value={bases}>{children}</VariantBasesContext.Provider>;
}

/**
 * 图片的用途 → 可选宽度与显示尺寸。
 * thumb：订单行、缩略图等不超过 120 像素的小图；card：商品卡，最大 480，手机高分屏上也够清楚，换来首页流量小；
 * feature：首页大图卡与轮播图；main：详情页主图，手机按 70vw 取 960 一档（按 100vw 会取 1600，流量多一倍而看不出差别）。
 */
const PRESETS = {
  thumb: { widths: [240], sizes: undefined },
  card: { widths: [240, 480], sizes: "(min-width: 1280px) 296px, (min-width: 1024px) 24vw, (min-width: 768px) 32vw, 48vw" },
  feature: { widths: [480, 960, 1600], sizes: "(min-width: 1280px) 616px, (min-width: 768px) 50vw, 70vw" },
  main: { widths: [480, 960, 1600], sizes: "(min-width: 1280px) 616px, (min-width: 768px) 50vw, 70vw" },
} satisfies Record<string, { widths: VariantWidth[]; sizes?: string }>;

type Props = Omit<ComponentPropsWithoutRef<"img">, "src" | "srcSet" | "sizes" | "alt"> & { src: string; alt: string; use: keyof typeof PRESETS };

/** 按显示尺寸取小图的 img（cn-#135）：外部图片、签名地址与未配置小图服务的环境用原图。 */
export function SizedImage({ src, alt, use, ...rest }: Props) {
  const bases = useContext(VariantBasesContext);
  const { widths, sizes } = PRESETS[use];
  const s = variantSources(src, widths, bases);
  const responsive = s.srcSet && sizes ? { srcSet: s.srcSet, sizes } : {};
  // sizes、srcSet 放在 src 前面：Safari 按属性顺序设置，先设 src 会多下载一张
  // eslint-disable-next-line @next/next/no-img-element
  return <img {...rest} {...responsive} src={s.src} alt={alt} />;
}
