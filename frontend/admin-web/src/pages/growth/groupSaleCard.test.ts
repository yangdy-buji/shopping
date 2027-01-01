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

  it("主推商品一张大图，不裁切；写现价和按钮", async () => {
    const f = await drawCard(item("1", { priceVaries: true, price: "20.00" }), "¥");
    expect(f.type).toBe("image/jpeg");
    expect(texts).toEqual(["¥20起", "去看看 ›"]);
    expect(images).toEqual([{ src: "https://img.test/1.jpg?card=1", x: 0, y: 75, w: 1000, h: 500 }]);
  });

  it("没有图和价格时只写按钮", async () => {
    await drawCard(item("1", { price: null, imageUrl: null }), "¥");
    expect(texts).toEqual(["去看看 ›"]);
    expect(images).toEqual([]);
  });

  it("图片加载不出来就报错，不出缺图的卡片", async () => {
    failUrl = "https://img.test/2.jpg";
    await expect(drawCard(item("2"), "¥")).rejects.toThrow("商品图片加载失败");
  });
});
