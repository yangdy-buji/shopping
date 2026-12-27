/**
 * 商品图的小图（cn-#135）：公开图片地址 {前缀}/product/… 或 {前缀}/assets/… 换成 {前缀}/img/{宽}/….webp，由网关与 imgproxy 按宽生成。
 * 宽度必须与网关开放的四档一致（deploy/docker/nginx/templates/image-variants.inc.template）。
 */
export const VARIANT_WIDTHS = [240, 480, 960, 1600] as const;
export type VariantWidth = (typeof VARIANT_WIDTHS)[number];

/** 与网关的对象键规则一致：不含查询串，签名地址（私有图片）因此保持原样；SVG、GIF 不处理。 */
const KEY = /^\/((?:product|assets)\/[A-Za-z0-9/_.-]+\.(?:jpe?g|png|webp))$/i;

/** 有小图服务的公开前缀（IMAGE_VARIANT_BASES，空格分隔）；空表示一律用原图（本机开发）。只在服务端读取。 */
export function imageVariantBases(value = process.env.IMAGE_VARIANT_BASES): string[] {
  return (value ?? "")
    .split(/\s+/)
    .map((b) => b.replace(/\/+$/, ""))
    .filter(Boolean);
}

/** 某一宽度的小图地址；不是本站公开图片时返回 null。 */
export function variantUrl(url: string, width: VariantWidth, bases: readonly string[]): string | null {
  for (const base of bases) {
    const key = url.startsWith(`${base}/`) ? KEY.exec(url.slice(base.length))?.[1] : undefined;
    if (key) return `${base}/img/${width}/${key}.webp`;
  }
  return null;
}

/** img 的 src 与 srcSet；没有小图时只给原图。src（不认 srcSet 的浏览器用）取最大一档。 */
export function variantSources(url: string, widths: readonly VariantWidth[], bases: readonly string[]): { src: string; srcSet?: string } {
  const all = widths.flatMap((w) => {
    const u = variantUrl(url, w, bases);
    return u ? [{ u, w }] : [];
  });
  if (all.length === 0) return { src: url };
  return { src: all[all.length - 1].u, srcSet: all.map(({ u, w }) => `${u} ${w}w`).join(", ") };
}

/** 商品图文（已由后端净化的 HTML）里的图片换成 960 宽的小图，并改为滚动到附近才加载。 */
export function rewriteDetailImages(html: string, bases: readonly string[]): string {
  return html.replace(/<img\b[^>]*>/gi, (tag) => {
    const sized = tag.replace(/(\ssrc=)(["'])(.*?)\2/i, (all, attr: string, quote: string, url: string) => {
      const u = variantUrl(url, 960, bases);
      return u ? `${attr}${quote}${u}${quote}` : all;
    });
    return /\sloading=/i.test(sized) ? sized : sized.replace(/^<img/i, '<img loading="lazy" decoding="async"');
  });
}
