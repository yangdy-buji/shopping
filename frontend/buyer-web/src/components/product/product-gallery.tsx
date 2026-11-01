"use client";

import clsx from "clsx";
import Image from "next/image";
import { useState } from "react";

export interface GalleryImage {
  url: string;
  alt: string;
}

/**
 * 图集：主图优先加载（LCP），缩略图切换。图片地址来自对象存储（本地 MinIO、AWS 阶段 CloudFront），暂不经 Next 图片优化
 * （unoptimized，设计变更 #95）。
 */
export function ProductGallery({ images, title }: { images: GalleryImage[]; title: string }) {
  const [index, setIndex] = useState(0);
  if (images.length === 0) {
    return (
      <div className="flex aspect-square items-center justify-center rounded-lg bg-surface-muted text-ink-muted">
        No image available
      </div>
    );
  }
  const current = images[Math.min(index, images.length - 1)];
  return (
    <div className="space-y-3">
      <div className="relative aspect-square overflow-hidden rounded-lg bg-surface-muted">
        <Image
          src={current.url}
          alt={current.alt || title}
          fill
          priority
          unoptimized
          sizes="(min-width: 768px) 50vw, 100vw"
          className="object-contain"
        />
      </div>
      {images.length > 1 && (
        <ul className="flex flex-wrap gap-2" aria-label="Product images">
          {images.map((img, i) => (
            <li key={img.url}>
              <button
                type="button"
                onClick={() => setIndex(i)}
                aria-label={`Show image ${i + 1} of ${images.length}`}
                aria-pressed={i === index}
                className={clsx(
                  "relative block h-16 w-16 overflow-hidden rounded border",
                  i === index ? "border-brand-600 ring-1 ring-brand-600" : "border-line",
                )}
              >
                <Image src={img.url} alt="" fill unoptimized sizes="64px" className="object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
