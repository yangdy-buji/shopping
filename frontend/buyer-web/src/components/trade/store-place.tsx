"use client";

import { useEffect, useRef, useState } from "react";
import { useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { SizedImage } from "@/components/ui/sized-image";
import { amapUrl, mapImageUrl, tencentMapUrl } from "@/lib/store-map";

const LINK = "inline-flex min-h-11 items-center rounded-full border border-line-strong px-4 text-sm font-semibold text-brand-600 hover:bg-brand-50";

/** 门店在哪（cn-#151）：小地图、导航、复制地址、门头照。没有坐标时只有复制地址；小地图加载不出来就收起，导航按钮照常。 */
export function StorePlace({ name, address, longitude, latitude, photos }: { name: string; address: string; longitude?: string | null; latitude?: string | null; photos?: string[] | null }) {
  const t = useTranslations("trade.storePlace");
  const { storeMapKey } = useSiteParams();
  const [mapBroken, setMapBroken] = useState(false);
  const [copied, setCopied] = useState<"ok" | "failed" | null>(null);
  const [shown, setShown] = useState<number | null>(null);
  const point = longitude && latitude ? { longitude, latitude, name, address } : null;
  const map = point && !mapBroken ? mapImageUrl(point, storeMapKey) : undefined;
  const pics = photos ?? [];
  const alt = (i: number) => (i === 0 ? t("frontPhoto", { store: name }) : t("photo", { store: name, n: i + 1 }));

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(address);
      setCopied("ok");
    } catch {
      setCopied("failed");
    }
  };

  return (
    <div className="space-y-3 pt-1" data-testid="store-place">
      {point && map && (
        <a href={tencentMapUrl(point)} target="_blank" rel="noopener noreferrer" className="block overflow-hidden rounded-[var(--radius-control)] border border-line">
          {/* 外部静态图，不走小图服务 */}
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src={map} alt={t("mapAlt", { store: name })} width={640} height={280} loading="lazy" className="block h-auto w-full" onError={() => setMapBroken(true)} />
        </a>
      )}
      <div className="flex flex-wrap gap-2">
        {point && (
          <>
            <a className={LINK} href={amapUrl(point)} target="_blank" rel="noopener noreferrer">{t("amap")}</a>
            <a className={LINK} href={tencentMapUrl(point)} target="_blank" rel="noopener noreferrer">{t("tencent")}</a>
          </>
        )}
        <button type="button" className={LINK} onClick={copy}>{t("copy")}</button>
      </div>
      <p role="status" className="text-sm text-ink-muted empty:hidden">{copied === "ok" ? t("copied") : copied === "failed" ? t("copyFailed") : ""}</p>
      {pics.length > 0 && (
        <ul className="flex flex-wrap gap-2">
          {pics.map((src, i) => (
            <li key={src}>
              <button type="button" className="block overflow-hidden rounded-[var(--radius-control)] border border-line" aria-label={t("enlarge", { photo: alt(i) })} onClick={() => setShown(i)}>
                <SizedImage use="thumb" src={src} alt="" width={96} height={96} loading="lazy" className="block size-24 object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
      {shown !== null && pics[shown] && <PhotoDialog src={pics[shown]} alt={alt(shown)} close={t("close")} onClose={() => setShown(null)} />}
    </div>
  );
}

function PhotoDialog({ src, alt, close, onClose }: { src: string; alt: string; close: string; onClose: () => void }) {
  const box = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = box.current;
    if (d && !d.open) d.showModal();
  }, []);
  return (
    <dialog ref={box} aria-label={alt} onClose={onClose} onClick={(e) => e.target === e.currentTarget && box.current?.close()} className="m-auto max-w-[min(94vw,960px)] rounded-[var(--radius-control)] bg-surface p-3 backdrop:bg-black/60">
      <SizedImage use="main" src={src} alt={alt} className="block max-h-[78vh] w-auto max-w-full object-contain" />
      <button type="button" className={`mt-3 ${LINK}`} onClick={() => box.current?.close()}>{close}</button>
    </dialog>
  );
}
