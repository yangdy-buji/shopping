import { afterEach, describe, expect, it, vi } from "vitest";
import { hasJpegExif, prepareImage } from "../src/image-prepare";

/** 最小 JPEG 头：可选 EXIF 段，后接 SOS。 */
function jpeg(exif: boolean, name = "a.jpg"): File {
  const app0 = [0xff, 0xe0, 0x00, 0x04, 0x00, 0x00];
  const app1 = [0xff, 0xe1, 0x00, 0x08, 0x45, 0x78, 0x69, 0x66, 0x00, 0x00];
  return new File([new Uint8Array([0xff, 0xd8, ...app0, ...(exif ? app1 : []), 0xff, 0xda, 0x00, 0x04, 0, 0, 0, 0, 0, 0])], name, { type: "image/jpeg" });
}

/** 假的浏览器解码与画布：记录画布尺寸，输出指定类型。 */
function browser(width: number, height: number, outType?: string) {
  const canvas = {
    width: 0,
    height: 0,
    getContext: () => ({ drawImage: vi.fn(), imageSmoothingQuality: "low" }),
    toBlob: (cb: (b: Blob) => void, type: string) => cb(new Blob(["small"], { type: outType ?? type })),
  };
  const close = vi.fn();
  vi.stubGlobal("createImageBitmap", vi.fn(async () => ({ width, height, close })));
  vi.stubGlobal("document", { createElement: () => canvas });
  return { canvas, close };
}

afterEach(() => vi.unstubAllGlobals());

describe("prepareImage", () => {
  it("超过上限的图按比例缩小，文件名与类型不变", async () => {
    const { canvas, close } = browser(6000, 4000);
    const r = await prepareImage(new File(["x"], "big.png", { type: "image/png" }), { maxEdge: 3000 });
    expect([canvas.width, canvas.height]).toEqual([3000, 2000]);
    expect([r.file.name, r.file.type, r.longestEdge]).toEqual(["big.png", "image/png", 3000]);
    expect(close).toHaveBeenCalled();
  });

  it("尺寸合适且没有 EXIF 的原样返回，不重复压缩", async () => {
    browser(1200, 900);
    const f = jpeg(false);
    expect(await prepareImage(f, { maxEdge: 3000 })).toEqual({ file: f, longestEdge: 1200 });
  });

  it("带 EXIF 的 JPEG 重新编码、不放大", async () => {
    const { canvas } = browser(1200, 900);
    const f = jpeg(true);
    const r = await prepareImage(f, { maxEdge: 3000 });
    expect(r.file).not.toBe(f);
    expect(canvas.width).toBe(1200);
  });

  it("文件超过大小上限的重新压缩", async () => {
    browser(1200, 900);
    const f = jpeg(false);
    expect((await prepareImage(f, { maxEdge: 3000, maxBytes: 5 })).file).not.toBe(f);
  });

  it("浏览器不能编码该格式、解不开图片、不支持的类型都用原文件", async () => {
    browser(6000, 4000, "image/png");
    const webp = new File(["x"], "a.webp", { type: "image/webp" });
    expect((await prepareImage(webp, { maxEdge: 3000 })).file).toBe(webp);
    vi.stubGlobal("createImageBitmap", vi.fn(async () => Promise.reject(new Error("bad image"))));
    expect(await prepareImage(webp, { maxEdge: 3000 })).toEqual({ file: webp, longestEdge: null });
    const video = new File(["x"], "a.mp4", { type: "video/mp4" });
    expect((await prepareImage(video, { maxEdge: 10 })).file).toBe(video);
  });
});

describe("hasJpegExif", () => {
  it("只认 JPEG 图像数据之前的 EXIF 段", async () => {
    const bytes = async (f: File) => new Uint8Array(await f.arrayBuffer());
    expect(hasJpegExif(await bytes(jpeg(true)))).toBe(true);
    expect(hasJpegExif(await bytes(jpeg(false)))).toBe(false);
    expect(hasJpegExif(new Uint8Array([1, 2, 3]))).toBe(false);
  });
});
