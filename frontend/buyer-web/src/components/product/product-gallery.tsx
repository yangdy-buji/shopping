"use client";

import clsx from "clsx";
import Image from "next/image";
import { useState } from "react";
import { useTranslations } from "next-intl";

export interface GalleryImage {
  url: string;
  alt: string;
}

/**
 * 图集：主图优先加载（LCP），缩略图切换。图片地址来自对象存储（本地 MinIO、AWS 阶段 CloudFront），暂不经 Next 图片优化
 * （unoptimized，设计变更 #95）。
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
        <Image
          src={current.url}
          alt={current.alt || title}
          fill
          // 首屏主图是详情页的 LCP 元素：预加载、提高抓取优先级、不懒加载（Next 16 起 priority 已弃用，改用 preload + fetchPriority）
          preload
          fetchPriority="high"
          loading="eager"
          unoptimized
          sizes="(min-width: 768px) 50vw, 100vw"
          className="object-contain"
        />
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
                <Image src={img.url} alt="" fill unoptimized sizes="(min-width: 768px) 12vw, 25vw" className="object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
