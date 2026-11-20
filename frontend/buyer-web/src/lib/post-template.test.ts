// @vitest-environment node
import { describe, expect, it } from "vitest";
import { canonical, checkRequest, fetchImage, sign, type RenderParams } from "./post-template";

const KEY = "test-render-key";
const BASE: RenderParams = {
  template: "price-badge",
  ratio: "4:5",
  title: "Cozy\nMug",
  sub: "$19.99",
  exp: 1893456000,
  images: ["https://img.example.com/a.jpg"],
};

function url(p: RenderParams, sig?: string) {
  const q = new URLSearchParams({ ratio: p.ratio, title: p.title.replace(/\n/g, " "), sub: p.sub, exp: String(p.exp) });
  p.images.forEach((i) => q.append("img", i));
  if (sig !== undefined) q.append("sig", sig);
  return new URL(`http://buyer-web:3000/api/internal/post-template/${p.template}?${q}`);
}

describe("post-template 签名（与后端 RenderSignatureTest 同一组测试向量）", () => {
  it("规范串与签名与后端一致", () => {
    expect(canonical(BASE)).toBe("price-badge\n4:5\nCozy Mug\n$19.99\n1893456000\nhttps://img.example.com/a.jpg");
    expect(sign(KEY, canonical(BASE))).toBe("850538f34e9d7fe6a0186c54aa9d76184855fd73b9c4cca4097aeabd37e78b92");
  });

  it("签名正确且未过期才放行", () => {
    const now = BASE.exp - 60;
    const sig = sign(KEY, canonical(BASE));
    const ok = checkRequest("price-badge", url(BASE, sig), KEY, now);
    expect(ok.ok).toBe(true);
    expect(checkRequest("price-badge", url(BASE), KEY, now)).toEqual({ ok: false, status: 403 });
    expect(checkRequest("price-badge", url(BASE, "0".repeat(64)), KEY, now)).toEqual({ ok: false, status: 403 });
    expect(checkRequest("price-badge", url(BASE, sig), "other-key", now)).toEqual({ ok: false, status: 403 });
    expect(checkRequest("price-badge", url(BASE, sig), KEY, BASE.exp + 1)).toEqual({ ok: false, status: 403 });
    // 有效期超过 10 分钟视为伪造
    expect(checkRequest("price-badge", url(BASE, sig), KEY, BASE.exp - 3600)).toEqual({ ok: false, status: 403 });
    expect(checkRequest("unknown", url(BASE, sig), KEY, now)).toEqual({ ok: false, status: 404 });
  });

  it("改了任一参数（含图片地址）签名即失效", () => {
    const sig = sign(KEY, canonical(BASE));
    const tampered = { ...BASE, images: ["http://169.254.169.254/latest/meta-data"] };
    expect(checkRequest("price-badge", url(tampered, sig), KEY, BASE.exp - 60)).toEqual({ ok: false, status: 403 });
  });

  it("拉图失败或类型不对返回 null", async () => {
    const png = (async () => new Response(new Uint8Array([1, 2, 3]), { headers: { "content-type": "image/png" } })) as typeof fetch;
    expect(await fetchImage("https://x/a.png", png)).toBe("data:image/png;base64,AQID");
    const html = (async () => new Response("<html>", { headers: { "content-type": "text/html" } })) as typeof fetch;
    expect(await fetchImage("https://x/a", html)).toBeNull();
    const boom = (async () => {
      throw new Error("down");
    }) as typeof fetch;
    expect(await fetchImage("https://x/a", boom)).toBeNull();
  });
});
