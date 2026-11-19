// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { canonical, sign, type RenderParams } from "@/lib/post-template";
import { GET } from "./route";

const rendered = vi.hoisted(() => [] as Array<{ width: number; height: number }>);
vi.mock("next/og", () => ({
  ImageResponse: class extends Response {
    constructor(_el: unknown, opts: { width: number; height: number }) {
      super(new Uint8Array([137, 80, 78, 71]), { headers: { "content-type": "image/png" } });
      rendered.push({ width: opts.width, height: opts.height });
    }
  },
}));

const KEY = "route-test-key";

function request(p: RenderParams, signed = true) {
  const q = new URLSearchParams({ ratio: p.ratio, title: p.title, sub: p.sub, exp: String(p.exp) });
  p.images.forEach((i) => q.append("img", i));
  if (signed) q.append("sig", sign(KEY, canonical(p)));
  return new Request(`http://buyer-web:3000/api/internal/post-template/${p.template}?${q}`);
}

const call = (p: RenderParams, signed = true) => GET(request(p, signed), { params: Promise.resolve({ template: p.template }) });

describe("GET /api/internal/post-template/[template]", () => {
  const exp = () => Math.floor(Date.now() / 1000) + 300;
  beforeEach(() => {
    rendered.length = 0;
    vi.stubEnv("GROWTH_RENDER_KEY", KEY);
  });
  afterEach(() => vi.unstubAllEnvs());

  it("没配密钥时接口不存在", async () => {
    vi.stubEnv("GROWTH_RENDER_KEY", "");
    expect((await call({ template: "main-title", ratio: "1:1", title: "t", sub: "", exp: exp(), images: [] })).status).toBe(404);
  });

  it("无签名 403", async () => {
    const res = await call({ template: "main-title", ratio: "1:1", title: "t", sub: "", exp: exp(), images: [] }, false);
    expect(res.status).toBe(403);
    expect(rendered).toHaveLength(0);
  });

  it("四个比例尺寸正确", async () => {
    const sizes: Record<string, [number, number]> = { "1:1": [1080, 1080], "4:5": [1080, 1350], "2:3": [1000, 1500], "9:16": [1080, 1920] };
    for (const [ratio, [w, h]] of Object.entries(sizes)) {
      const res = await call({ template: "price-badge", ratio, title: "Cozy Mug", sub: "$19.99", exp: exp(), images: [] });
      expect(res.status).toBe(200);
      expect(res.headers.get("content-type")).toBe("image/png");
      expect(rendered.at(-1)).toEqual({ width: w, height: h });
    }
  });

  it("比例不认识 400", async () => {
    expect((await call({ template: "collage", ratio: "3:1", title: "t", sub: "", exp: exp(), images: [] })).status).toBe(400);
  });
});
