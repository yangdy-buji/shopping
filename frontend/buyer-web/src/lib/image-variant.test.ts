import { describe, expect, it } from "vitest";
import { imageVariantBases, rewriteDetailImages, variantSources, variantUrl } from "./image-variant";

const BASES = ["https://www.example.test/shop-media", "https://static.example.test"];

describe("小图地址（cn-#135）", () => {
  it("公开前缀下的图片换成对应宽度的 WebP", () => {
    expect(variantUrl("https://www.example.test/shop-media/product/2026/12/a.jpg", 480, BASES)).toBe("https://www.example.test/shop-media/img/480/product/2026/12/a.jpg.webp");
    expect(variantUrl("https://static.example.test/assets/b.PNG", 240, BASES)).toBe("https://static.example.test/img/240/assets/b.PNG.webp");
  });

  it("外部图片、签名地址、私有前缀、矢量图与动图保持原图", () => {
    for (const url of [
      "https://other.test/product/a.jpg",
      "https://static.example.test/product/a.jpg?X-Amz-Signature=s",
      "https://static.example.test/aftersale/a.jpg",
      "https://static.example.test/assets/a.svg",
      "https://static.example.test/assets/a.gif",
      "https://static.example.test/product/a%20b.jpg",
      "https://static.example.test.evil.test/product/a.jpg",
    ]) {
      expect(variantUrl(url, 480, BASES), url).toBeNull();
      expect(variantSources(url, [240, 480], BASES)).toEqual({ src: url });
    }
  });

  it("环境变量按空格分隔、去掉末尾斜杠；未配置时一律原图", () => {
    expect(imageVariantBases(" https://a.test/  https://b.test/m ")).toEqual(["https://a.test", "https://b.test/m"]);
    expect(imageVariantBases("")).toEqual([]);
    expect(variantSources("https://a.test/product/a.jpg", [480], [])).toEqual({ src: "https://a.test/product/a.jpg" });
  });

  it("srcSet 列出各档，src 取最大一档", () => {
    const s = variantSources("https://static.example.test/product/a.jpg", [240, 480], BASES);
    expect(s.src).toBe("https://static.example.test/img/480/product/a.jpg.webp");
    expect(s.srcSet).toBe("https://static.example.test/img/240/product/a.jpg.webp 240w, https://static.example.test/img/480/product/a.jpg.webp 480w");
  });

  it("商品图文里的图片换小图并懒加载，其余内容不变", () => {
    const html = '<p>src="x"</p><img src="https://static.example.test/product/a.jpg" alt="A"><img alt="B" src=\'https://other.test/b.jpg\' loading="eager" />';
    expect(rewriteDetailImages(html, BASES)).toBe(
      '<p>src="x"</p><img loading="lazy" decoding="async" src="https://static.example.test/img/960/product/a.jpg.webp" alt="A"><img alt="B" src=\'https://other.test/b.jpg\' loading="eager" />',
    );
  });
});
