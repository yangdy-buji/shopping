import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { GroupSaleItem } from "./groupSaleApi";
import { drawCard } from "./groupSaleCard";

const item = (id: string, over: Partial<GroupSaleItem> = {}): GroupSaleItem => ({
  productId: id,
  title: `商品${id}`,
  imageUrl: `https://img.test/${id}.jpg`,
  price: "19.90",
  priceVaries: false,
  available: true,
  ...over,
});

/** jsdom 没有画布：用记录调用的假画布，核对写了什么字、图片怎么裁。 */
describe("群选卡片图", () => {
  const texts: string[] = [];
  const images: { src: string; x: number; y: number; w: number; h: number }[] = [];
  let failUrl = "";

  beforeEach(() => {
    texts.length = 0;
    images.length = 0;
    failUrl = "";
    const ctx = {
      fillText: (s: string) => texts.push(s),
      drawImage: (img: { src: string }, x: number, y: number, w: number, h: number) => images.push({ src: img.src, x, y, w, h }),
      measureText: (s: string) => ({ width: s.length * 40 }),
      ...Object.fromEntries(["fillRect", "save", "restore", "beginPath", "roundRect", "clip", "fill"].map((k) => [k, () => undefined])),
    };
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(ctx as never);
    vi.spyOn(HTMLCanvasElement.prototype, "toBlob").mockImplementation((cb, type) => cb(new Blob(["jpg"], { type })));
    vi.stubGlobal(
      "Image",
      class {
        crossOrigin = "";
        naturalWidth = 400;
        naturalHeight = 200;
        onload = () => undefined;
        onerror = () => undefined;
        #src = "";
        get src() {
          return this.#src;
        }
        set src(v: string) {
          this.#src = v;
          queueMicrotask(() => (failUrl && v.startsWith(failUrl) ? this.onerror() : this.onload()));
        }
      },
    );
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("写标题、现价、件数和按钮；图片按原比例铺满格子", async () => {
    const f = await drawCard("第 1 期", [item("1"), item("2", { priceVaries: true, price: "20.00" }), item("3", { price: null, imageUrl: null })], "¥");
    expect(f.type).toBe("image/jpeg");
    expect(texts).toEqual(["第 1 期", "¥19.9", "¥20起", "共 3 件，直接下单", "去选购"]);
    expect(images.map((i) => i.src)).toEqual(["https://img.test/1.jpg?card=1", "https://img.test/2.jpg?card=1"]);
    for (const i of images) expect(i.w / i.h).toBeCloseTo(2);
    expect(images[0].h).toBeCloseTo(544);
  });

  it("超过 6 件只画前 6 件，件数写全；标题过长截断", async () => {
    await drawCard("长".repeat(40), Array.from({ length: 8 }, (_, i) => item(String(i))), "¥");
    expect(images).toHaveLength(6);
    expect(texts).toContain("共 8 件，直接下单");
    expect(texts[0]).toMatch(/^长+…$/);
    expect(texts[0].length * 40).toBeLessThanOrEqual(936);
  });

  it("有图片加载不出来就报错，不出缺图的卡片", async () => {
    failUrl = "https://img.test/2.jpg";
    await expect(drawCard("第 1 期", [item("1"), item("2"), item("3")], "¥")).rejects.toThrow("商品图片加载失败");
  });
});
