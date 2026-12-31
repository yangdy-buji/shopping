import { t } from "../../i18n";
import type { GroupSaleItem } from "./groupSaleApi";

/** 微信分享卡片图固定 5:4。 */
const W = 1000;
const H = 800;
const RED = "#e1251b";
const FONT = '"PingFang SC","Microsoft YaHei","Noto Sans CJK SC",sans-serif';
const MAX_CELLS = 6;

export interface Cell {
  x: number;
  y: number;
  w: number;
  h: number;
}

/** 商品格子：不超过 3 件排一行，4 件 2×2，再多排两行、第二行不满时居中；最多 6 格。 */
export function layout(count: number, top = 132, bottom = 676, pad = 24, gap = 16): Cell[] {
  const n = Math.min(count, MAX_CELLS);
  if (n === 0) return [];
  const rows = n <= 3 ? [n] : n === 4 ? [2, 2] : [3, n - 3];
  const cols = Math.max(...rows);
  const w = (W - pad * 2 - gap * (cols - 1)) / cols;
  const h = (bottom - top - gap * (rows.length - 1)) / rows.length;
  return rows.flatMap((k, r) => {
    const left = (W - (k * w + (k - 1) * gap)) / 2;
    return Array.from({ length: k }, (_, i) => ({ x: left + i * (w + gap), y: top + r * (h + gap), w, h }));
  });
}

/** 去掉价格末尾的 0：19.90 显示 19.9，20.00 显示 20。 */
export const shortPrice = (price: string) => (price.includes(".") ? price.replace(/\.?0+$/, "") : price);

function loadImage(url: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    // 图片在另一个域名上，不带这个画布就不能导出
    img.crossOrigin = "anonymous";
    img.onload = () => resolve(img);
    img.onerror = () => reject(new Error(t("商品图片加载失败，请重试")));
    // 同一张图页面上可能已按不带跨域头的方式缓存过，加参数避免命中
    img.src = `${url}${url.includes("?") ? "&" : "?"}card=1`;
  });
}

function fit(ctx: CanvasRenderingContext2D, text: string, max: number): string {
  if (ctx.measureText(text).width <= max) return text;
  let s = text;
  while (s && ctx.measureText(`${s}…`).width > max) s = s.slice(0, -1);
  return `${s}…`;
}

/** 在浏览器里拼卡片图：标题、商品图与现价、按钮。有图片加载不出来就报错，不出缺图的卡片。 */
export async function drawCard(title: string, items: GroupSaleItem[], symbol: string): Promise<File> {
  const cells = layout(items.length);
  const images = await Promise.all(cells.map((_, i) => (items[i].imageUrl ? loadImage(items[i].imageUrl) : null)));
  const canvas = document.createElement("canvas");
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext("2d");
  if (!ctx) throw new Error(t("这个浏览器不能生成图片"));
  ctx.fillStyle = "#fff";
  ctx.fillRect(0, 0, W, H);
  ctx.fillStyle = RED;
  ctx.fillRect(0, 0, W, 108);
  ctx.fillStyle = "#fff";
  ctx.textBaseline = "middle";
  ctx.font = `600 52px ${FONT}`;
  ctx.fillText(fit(ctx, title, W - 64), 32, 56);

  cells.forEach((c, i) => {
    const img = images[i];
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(c.x, c.y, c.w, c.h, 16);
    ctx.clip();
    ctx.fillStyle = "#f5f5f5";
    ctx.fillRect(c.x, c.y, c.w, c.h);
    if (img) {
      const s = Math.max(c.w / img.naturalWidth, c.h / img.naturalHeight);
      const w = img.naturalWidth * s;
      const h = img.naturalHeight * s;
      ctx.drawImage(img, c.x + (c.w - w) / 2, c.y + (c.h - h) / 2, w, h);
    }
    const price = items[i].price;
    if (price) {
      const text = symbol + shortPrice(price) + (items[i].priceVaries ? t("起") : "");
      ctx.font = `700 40px ${FONT}`;
      ctx.fillStyle = RED;
      ctx.fillRect(c.x, c.y + c.h - 60, ctx.measureText(text).width + 36, 60);
      ctx.fillStyle = "#fff";
      ctx.fillText(text, c.x + 18, c.y + c.h - 29);
    }
    ctx.restore();
  });

  ctx.fillStyle = "#333";
  ctx.font = `500 40px ${FONT}`;
  ctx.fillText(t("共 {{n}} 件，直接下单", { n: items.length }), 32, 740);
  ctx.fillStyle = RED;
  ctx.beginPath();
  ctx.roundRect(W - 296, 700, 264, 80, 40);
  ctx.fill();
  ctx.fillStyle = "#fff";
  ctx.font = `600 42px ${FONT}`;
  ctx.textAlign = "center";
  ctx.fillText(t("去选购"), W - 164, 742);

  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.88));
  if (!blob) throw new Error(t("这个浏览器不能生成图片"));
  return new File([blob], "group-sale-card.jpg", { type: "image/jpeg" });
}
