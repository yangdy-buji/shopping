/** 图片上传前在浏览器里处理的要求（cn-#135）。 */
export interface PrepareImageOptions {
  /** 最长边上限（像素），超过就按比例缩小 */
  maxEdge: number;
  /** 文件上限（字节）：没超过尺寸但文件更大的也重新压缩 */
  maxBytes?: number;
  /** JPEG / WebP 的压缩质量，缺省 0.88 */
  quality?: number;
}

export interface PreparedImage {
  file: File;
  /** 上传文件的最长边像素；浏览器读不出来时为 null */
  longestEdge: number | null;
}

const TYPES = ["image/jpeg", "image/png", "image/webp"];
/** EXIF 段都在文件开头，读这么多足够判断 */
const HEADER_BYTES = 256 * 1024;

/** JPEG 是否带 EXIF（拍摄位置、设备等）：逐段找 APP1，到图像数据（SOS）为止。 */
export function hasJpegExif(bytes: Uint8Array): boolean {
  if (bytes[0] !== 0xff || bytes[1] !== 0xd8) return false;
  let i = 2;
  while (i + 10 <= bytes.length && bytes[i] === 0xff) {
    const marker = bytes[i + 1];
    if (marker === 0xda) return false;
    if (marker === 0xe1 && String.fromCharCode(...bytes.subarray(i + 4, i + 8)) === "Exif") return true;
    i += 2 + bytes[i + 2] * 256 + bytes[i + 3];
  }
  return false;
}

/**
 * 上传前处理：过大的图缩小；JPEG 带 EXIF 的重新编码，去掉拍摄位置等信息（方向先转正）；已经合适的原样返回，不重复压缩。
 * 格式不变，PNG 的透明底保留。视频、不支持的格式、浏览器解不开的图片原样返回，由后端照常校验。
 */
export async function prepareImage(file: File, { maxEdge, maxBytes, quality = 0.88 }: PrepareImageOptions): Promise<PreparedImage> {
  if (!TYPES.includes(file.type) || typeof createImageBitmap !== "function") return { file, longestEdge: null };
  let bitmap: ImageBitmap | undefined;
  try {
    bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
    const edge = Math.max(bitmap.width, bitmap.height);
    const tooLarge = edge > maxEdge;
    const exif = file.type === "image/jpeg" && hasJpegExif(new Uint8Array(await file.slice(0, HEADER_BYTES).arrayBuffer()));
    const tooHeavy = maxBytes !== undefined && file.size > maxBytes;
    if (!tooLarge && !exif && !tooHeavy) return { file, longestEdge: edge };

    const scale = Math.min(1, maxEdge / edge);
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(bitmap.width * scale));
    canvas.height = Math.max(1, Math.round(bitmap.height * scale));
    const ctx = canvas.getContext("2d");
    if (!ctx) return { file, longestEdge: edge };
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, file.type, quality));
    // 有的浏览器不能编码 WebP，会给出 PNG：类型对不上就用原图，避免文件名与内容不符
    if (!blob || blob.type !== file.type) return { file, longestEdge: edge };
    return { file: new File([blob], file.name, { type: blob.type }), longestEdge: Math.max(canvas.width, canvas.height) };
  } catch {
    return { file, longestEdge: null };
  } finally {
    bitmap?.close();
  }
}
