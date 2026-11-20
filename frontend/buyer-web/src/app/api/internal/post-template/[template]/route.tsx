import { ImageResponse } from "next/og";
import { RATIOS, checkRequest, fetchImage, type RenderParams } from "@/lib/post-template";

/**
 * 帖子模板出图（平台 SPI 计划 G2 步骤 3）：后端 growth 签名后经内网调用，验签后用 next/og（Satori）渲染 1:1、4:5、2:3、9:16 的 PNG。
 * 没配 GROWTH_RENDER_KEY 时整个接口当作不存在（404）；缺签名、签名不对或过期 403。网关对公网屏蔽 /api/internal/（deploy/docker/nginx）。
 * 模板：main-title（主图 + 标题）、price-badge（主图 + 价格角标）、collage（多图拼接）。拉不到图时用占位底色，不让整张失败。
 */
export const runtime = "nodejs";
export const dynamic = "force-dynamic";

const INK = "#1f1a17";
const PAPER = "#f4ede4";
const ACCENT = "#c2410c";

export async function GET(request: Request, { params }: { params: Promise<{ template: string }> }) {
  const secret = process.env.GROWTH_RENDER_KEY;
  if (!secret) return new Response(null, { status: 404 });
  const { template } = await params;
  const r = checkRequest(template, new URL(request.url), secret, Math.floor(Date.now() / 1000));
  if (!r.ok) return new Response(null, { status: r.status, headers: { "cache-control": "no-store" } });
  const [width, height] = RATIOS[r.params.ratio];
  const images = (await Promise.all(r.params.images.map((u) => fetchImage(u)))).filter((x): x is string => !!x);
  return new ImageResponse(<PostTemplate p={r.params} images={images} width={width} height={height} />, {
    width,
    height,
    headers: { "cache-control": "no-store" },
  });
}

function Photo({ src, w, h }: { src?: string; w: number; h: number }) {
  if (!src) return <div style={{ display: "flex", width: w, height: h, background: PAPER }} />;
  // eslint-disable-next-line @next/next/no-img-element -- next/og 只认 img
  return <img src={src} width={w} height={h} style={{ width: w, height: h, objectFit: "cover" }} alt="" />;
}

function PostTemplate({ p, images, width, height }: { p: RenderParams; images: string[]; width: number; height: number }) {
  const titleSize = Math.round(width / (p.title.length > 40 ? 18 : 13));
  if (p.template === "collage") {
    const cells = images.length ? images.slice(0, 4) : [undefined];
    const cols = cells.length === 1 ? 1 : 2;
    const rows = Math.ceil(cells.length / cols);
    const band = Math.round(height * 0.18);
    const cw = Math.floor(width / cols);
    const ch = Math.floor((height - band) / rows);
    return (
      <div style={{ display: "flex", flexDirection: "column", width, height, background: PAPER }}>
        <div style={{ display: "flex", flexWrap: "wrap", width, height: height - band }}>
          {cells.map((src, i) => (
            <Photo key={i} src={src} w={cw} h={ch} />
          ))}
        </div>
        <div
          style={{ display: "flex", alignItems: "center", height: band, padding: "0 6%", color: INK, fontSize: Math.round(band * 0.3), lineHeight: 1.15 }}
        >
          {p.title}
        </div>
      </div>
    );
  }
  return (
    <div style={{ display: "flex", position: "relative", width, height, background: PAPER }}>
      <Photo src={images[0]} w={width} h={height} />
      <div
        style={{
          display: "flex",
          position: "absolute",
          left: 0,
          bottom: 0,
          width,
          padding: "6% 7%",
          color: "#fff",
          fontSize: titleSize,
          lineHeight: 1.15,
          backgroundImage: "linear-gradient(to top, rgba(0,0,0,0.72), rgba(0,0,0,0))",
        }}
      >
        {p.title}
      </div>
      {p.template === "price-badge" && p.sub ? (
        <div
          style={{
            display: "flex",
            position: "absolute",
            top: Math.round(height * 0.05),
            right: Math.round(width * 0.05),
            alignItems: "center",
            justifyContent: "center",
            width: Math.round(width * 0.26),
            height: Math.round(width * 0.26),
            borderRadius: "50%",
            background: ACCENT,
            color: "#fff",
            fontSize: Math.round(width / 15),
            fontWeight: 700,
          }}
        >
          {p.sub}
        </div>
      ) : null}
    </div>
  );
}
