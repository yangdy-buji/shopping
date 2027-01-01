import { t } from "../../i18n";
import type { GroupSaleItem } from "./groupSaleApi";

/** 微信分享卡片图固定 5:4。 */
const W = 1000;
const H = 800;
const RED = "#e1251b";
const FONT = '"PingFang SC","Microsoft YaHei","Noto Sans CJK SC",sans-serif';
const BAR = 150;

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

/** 在浏览器里拼卡片图：主推商品一张大图（整件放下、不裁切），底部是现价和按钮。图片加载不出来就报错，不出缺图的卡片。 */
export async function drawCard(item: GroupSaleItem, symbol: string): Promise<File> {
  const img = item.imageUrl ? await loadImage(item.imageUrl) : null;
  const canvas = document.createElement("canvas");
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext("2d");
  if (!ctx) throw new Error(t("这个浏览器不能生成图片"));
  ctx.fillStyle = "#fff";
  ctx.fillRect(0, 0, W, H);
  if (img) {
    const s = Math.min(W / img.naturalWidth, (H - BAR) / img.naturalHeight);
    const w = img.naturalWidth * s;
    const h = img.naturalHeight * s;
    ctx.drawImage(img, (W - w) / 2, (H - BAR - h) / 2, w, h);
  }
  ctx.fillStyle = RED;
  ctx.fillRect(0, H - BAR, W, BAR);
  ctx.fillStyle = "#fff";
  ctx.textBaseline = "middle";
  if (item.price) {
    ctx.font = `700 88px ${FONT}`;
    ctx.fillText(symbol + shortPrice(item.price) + (item.priceVaries ? t("起") : ""), 40, H - BAR / 2);
  }
  ctx.font = `600 52px ${FONT}`;
  ctx.textAlign = "right";
  ctx.fillText(t("去看看 ›"), W - 40, H - BAR / 2);

  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.88));
  if (!blob) throw new Error(t("这个浏览器不能生成图片"));
  return new File([blob], "group-sale-card.jpg", { type: "image/jpeg" });
}
