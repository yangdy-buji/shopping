import { createHmac, timingSafeEqual } from "node:crypto";

/**
 * 帖子模板出图的签名与参数（平台 SPI 计划 G2，待定 G2-1）：后端 growth 用共享密钥 GROWTH_RENDER_KEY 签名，经内网调用
 * /api/internal/post-template/{template}，这里验签后用 next/og 渲染 PNG。网关对公网屏蔽 /api/internal/。
 * 规范串与后端 com.yuanyuan.growth.domain.RenderSignature 相同：模板、比例、标题、副标题、过期时间（epoch 秒）、各图片地址，换行连接；
 * 两边测试用同一组测试向量。签名覆盖图片地址，所以只能拉后端选定的图（不会被当作任意地址抓取器）。
 */
export const TEMPLATES = ["main-title", "price-badge", "collage"] as const;
export type Template = (typeof TEMPLATES)[number];

/** 比例 → 像素（宽、高）。 */
export const RATIOS: Record<string, readonly [number, number]> = {
  "1:1": [1080, 1080],
  "4:5": [1080, 1350],
  "2:3": [1000, 1500],
  "9:16": [1080, 1920],
};

/** 签名最长有效期（秒）：后端给 5 分钟，再大的过期时间视为伪造。 */
export const MAX_TTL_SECONDS = 600;
export const MAX_IMAGES = 4;

export interface RenderParams {
  template: Template;
  ratio: string;
  title: string;
  sub: string;
  exp: number;
  images: string[];
}

export const clean = (s: string | null | undefined) => (s ?? "").replace(/[\r\n]+/g, " ");

export function canonical(p: RenderParams): string {
  return [p.template, p.ratio, clean(p.title), clean(p.sub), String(p.exp), ...p.images.map(clean)].join("\n");
}

export function sign(key: string, text: string): string {
  return createHmac("sha256", key).update(text, "utf8").digest("hex");
}

function sameHex(a: string, b: string): boolean {
  if (!/^[0-9a-f]{64}$/.test(a) || !/^[0-9a-f]{64}$/.test(b)) return false;
  return timingSafeEqual(Buffer.from(a, "hex"), Buffer.from(b, "hex"));
}

export type CheckResult = { ok: true; params: RenderParams } | { ok: false; status: 400 | 403 | 404 };

/** 校验一个出图请求：模板不认识 404；缺签名、签名不对或已过期 403；参数不合法 400。 */
export function checkRequest(template: string, url: URL, secret: string, nowSeconds: number): CheckResult {
  if (!(TEMPLATES as readonly string[]).includes(template)) return { ok: false, status: 404 };
  const q = url.searchParams;
  const sig = q.get("sig");
  const exp = Number(q.get("exp"));
  if (!sig || !Number.isInteger(exp)) return { ok: false, status: 403 };
  const params: RenderParams = {
    template: template as Template,
    ratio: q.get("ratio") ?? "",
    title: q.get("title") ?? "",
    sub: q.get("sub") ?? "",
    exp,
    images: q.getAll("img"),
  };
  if (!sameHex(sign(secret, canonical(params)), sig)) return { ok: false, status: 403 };
  if (exp < nowSeconds || exp > nowSeconds + MAX_TTL_SECONDS) return { ok: false, status: 403 };
  if (!RATIOS[params.ratio] || params.images.length > MAX_IMAGES || params.title.length > 300 || params.sub.length > 40) {
    return { ok: false, status: 400 };
  }
  if (!params.images.every((u) => /^https?:\/\//.test(u))) return { ok: false, status: 400 };
  return { ok: true, params };
}

const IMAGE_TYPES = ["image/png", "image/jpeg", "image/gif"];
const MAX_IMAGE_BYTES = 8 * 1024 * 1024;

/** 拉一张图转成 data URL（5 秒超时、8 MB 上限、只收 png / jpeg / gif）；失败返回 null，由模板用占位底色。 */
export async function fetchImage(url: string, fetcher: typeof fetch = fetch): Promise<string | null> {
  try {
    const res = await fetcher(url, { signal: AbortSignal.timeout(5000), redirect: "error" });
    const type = (res.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase();
    if (!res.ok || !IMAGE_TYPES.includes(type)) return null;
    const buf = Buffer.from(await res.arrayBuffer());
    if (!buf.length || buf.length > MAX_IMAGE_BYTES) return null;
    return `data:${type};base64,${buf.toString("base64")}`;
  } catch {
    return null;
  }
}
