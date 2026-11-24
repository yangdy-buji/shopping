import { useState } from "react";
import { t } from "../../i18n";

/** 加载失败时的占位图（内联 SVG，不再发请求）。 */
const BROKEN =
  "data:image/svg+xml;utf8," +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64"><rect width="64" height="64" fill="#f0f0f0"/><path d="M14 46l12-14 8 9 6-7 10 12z" fill="#bfbfbf"/><circle cx="24" cy="22" r="5" fill="#bfbfbf"/></svg>',
  );

function Img({ url, alt, size }: { url: string; alt: string; size: number }) {
  const [broken, setBroken] = useState(false);
  return (
    <img
      src={broken ? BROKEN : url}
      alt={alt}
      width={size}
      height={size}
      loading="lazy"
      onError={() => setBroken(true)}
      style={{ objectFit: "cover", borderRadius: 4, display: "block" }}
    />
  );
}

/** 缩略图：没有地址显示文字“无图”；加载失败换占位图（地址变了重新尝试）；alt 用内容里写的替代文本。 */
export function Thumb({ url, alt, size = 48 }: { url?: string | null; alt: string; size?: number }) {
  if (!url) return <span style={{ display: "inline-block", width: size, color: "var(--ant-color-text-secondary, #666)", fontSize: 12 }}>{t("无图")}</span>;
  return <Img key={url} url={url} alt={alt} size={size} />;
}
