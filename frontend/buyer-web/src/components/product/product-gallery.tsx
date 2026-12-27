"use client";

import clsx from "clsx";
import { useState } from "react";
import { useTranslations } from "next-intl";
import { SizedImage } from "@/components/ui/sized-image";

export interface GalleryImage {
  url: string;
  alt: string;
}

/**
 * 图集：主图优先加载（LCP），缩略图切换。按显示尺寸取小图（SizedImage，cn-#135，取代 iteration-1 #95 的原图直出）。
 * square：主图框用正方形（中国站，商品图都是 1:1，4:5 的框上下会留白，cn-#110）；缺省 4:5。
 */
export function ProductGallery({ images, title, square = false }: { images: GalleryImage[]; title: string; square?: boolean }) {
  const t = useTranslations("product.productGallery");
  const [index, setIndex] = useState(0);
  if (images.length === 0) {
    return (
      <div className={clsx("flex items-center justify-center rounded-[var(--radius-panel)] bg-line text-ink-muted", square ? "aspect-square" : "aspect-[4/5]")}>{t("noImageAvailable")}</div>
    );
  }
  const current = images[Math.min(index, images.length - 1)];
  return (
    <div className="space-y-3">
      <div className={clsx("relative overflow-hidden rounded-[var(--radius-panel)] bg-surface", square ? "aspect-square" : "aspect-[4/5]")} data-testid="gallery-main">
        {/* 首屏主图是详情页的 LCP 元素：提高抓取优先级、不懒加载；React 服务端渲染时会为 fetchPriority=high 的图片输出预加载 */}
        <SizedImage use="main" src={current.url} alt={current.alt || title} fetchPriority="high" loading="eager" decoding="async" className="absolute inset-0 h-full w-full object-contain" />
      </div>
      {images.length > 1 && (
        <ul className={clsx("grid gap-3", square ? "grid-cols-5 lg:grid-cols-6" : "grid-cols-4")} aria-label={t("productImages")}>
          {images.map((img, i) => (
            <li key={img.url}>
              <button
                type="button"
                onClick={() => setIndex(i)}
                aria-label={t("showImage", { index: String(i + 1), total: String(images.length) })}
                aria-pressed={i === index}
                className={clsx(
                  "relative block aspect-square w-full overflow-hidden rounded-2xl bg-line",
                  i === index ? "border-2 border-brand-600" : "border-0",
                )}
              >
                <SizedImage use="thumb" src={img.url} alt="" loading="lazy" decoding="async" className="absolute inset-0 h-full w-full object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
