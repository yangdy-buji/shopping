import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { ImageVariantProvider, SizedImage } from "./sized-image";

const URL = "https://static.example.test/product/a.jpg";

afterEach(cleanup);

describe("SizedImage", () => {
  it("商品卡给出两档小图与显示尺寸", () => {
    render(
      <ImageVariantProvider bases={["https://static.example.test"]}>
        <SizedImage use="card" src={URL} alt="Mug" className="c" />
      </ImageVariantProvider>,
    );
    const img = screen.getByAltText("Mug");
    expect(img.getAttribute("srcset")).toContain("/img/240/product/a.jpg.webp 240w");
    expect(img.getAttribute("sizes")).toContain("48vw");
    expect(img.className).toBe("c");
  });

  it("缩略图只用 240 一档，不输出 srcset", () => {
    render(
      <ImageVariantProvider bases={["https://static.example.test"]}>
        <SizedImage use="thumb" src={URL} alt="Mug" />
      </ImageVariantProvider>,
    );
    const img = screen.getByAltText("Mug");
    expect(img.getAttribute("src")).toBe("https://static.example.test/img/240/product/a.jpg.webp");
    expect(img.hasAttribute("srcset")).toBe(false);
  });

  it("没有配置小图服务时用原图", () => {
    render(<SizedImage use="main" src={URL} alt="Mug" />);
    const img = screen.getByAltText("Mug");
    expect(img.getAttribute("src")).toBe(URL);
    expect(img.hasAttribute("srcset")).toBe(false);
  });
});
