import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { pageFixture } from "@/lib/product.fixture";
import UnavailablePage, { generateMetadata as unavailableMetadata } from "../product-unavailable/page";
import ProductPageRoute, { generateMetadata } from "./[slug]/page";

const session = vi.hoisted(() => ({ value: undefined as string | undefined }));
vi.mock("next/headers", () => ({
  cookies: async () => ({ get: (n: string) => (n === "SHOP_SID" && session.value ? { value: session.value } : undefined) }),
}));
vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));

function backend(status: number, body: unknown) {
  const f = vi.fn().mockImplementation(
    async () => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }),
  );
  vi.stubGlobal("fetch", f);
  return f;
}

function props(slug: string, v?: string | string[]) {
  return { params: Promise.resolve({ slug }), searchParams: Promise.resolve(v === undefined ? {} : { v }) };
}

describe("商品详情页 /p/[slug]", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("服务端取详情（带 v）并渲染", async () => {
    const f = backend(200, pageFixture());
    render(await ProductPageRoute(props("coolio-breeze-9007199254740993", "9007199254740995")));
    expect(screen.getByRole("heading", { level: 1, name: "Coolio Breeze Fan Black Large" })).toBeTruthy();
    expect(String(f.mock.calls[0][0])).toContain("/product-families/9007199254740993?v=9007199254740995");
  });

  it("登录买家只转发会话 Cookie；测试商品有标记、不收录（变更 iteration-5 #1056）", async () => {
    session.value = "abc-123";
    const f = backend(200, pageFixture({ testProduct: true }));
    render(await ProductPageRoute(props("coolio-breeze-9007199254740993")));
    session.value = undefined;
    expect(new Headers(f.mock.calls[0][1].headers).get("Cookie")).toBe("SHOP_SID=abc-123");
    expect(screen.getByText(/Test product\. Only test accounts/)).toBeTruthy();
    expect((await generateMetadata(props("coolio-breeze-9007199254740993"))).robots).toEqual({ index: false, follow: false });
  });

  it("多个 v 参数按未指定处理", async () => {
    const f = backend(200, pageFixture());
    await ProductPageRoute(props("coolio-breeze-9007199254740993", ["1", "2"]));
    expect(String(f.mock.calls[0][0])).toMatch(/product-families\/9007199254740993$/);
  });

  it("metadata：标题、描述、canonical 指向款页、OG 图", async () => {
    backend(200, pageFixture());
    const md = await generateMetadata(props("coolio-breeze-9007199254740993", "9007199254740995"));
    expect(md.title).toBe("Coolio Breeze Fan Black Large");
    expect(md.alternates?.canonical).toBe("/p/coolio-breeze-9007199254740993");
    expect(md.description).toContain("Remote control");
    expect(md.openGraph?.images).toEqual([{ url: "https://img.example/main.jpg" }]);

    backend(200, pageFixture({ bulletPoints: [], mainImage: undefined }));
    const bare = await generateMetadata(props("coolio-breeze-1"));
    expect(bare.description).toBeUndefined();
    expect(bare.openGraph?.images).toBeUndefined();
  });

  it("410 兜底渲染下线页且不收录", async () => {
    backend(410, { code: "PRODUCT_GONE", message: "This item is no longer available." });
    render(await ProductPageRoute(props("coolio-breeze-9")));
    expect(screen.getByRole("heading", { level: 1, name: "This item is no longer available" })).toBeTruthy();
    expect((await generateMetadata(props("coolio-breeze-9"))).robots).toEqual({ index: false });
  });

  it("404 与非法段走 notFound；其他错误抛给错误边界", async () => {
    backend(404, { code: "PRODUCT_FAMILY_NOT_FOUND", message: "Product family not found." });
    await expect(ProductPageRoute(props("coolio-breeze-8"))).rejects.toThrow();
    await expect(ProductPageRoute(props("no-id"))).rejects.toThrow();
    backend(500, { code: "COMMON_INTERNAL", message: "Something went wrong." });
    await expect(ProductPageRoute(props("coolio-breeze-7"))).rejects.toThrow("Something went wrong.");
  });

  it("下线落地页不收录", async () => {
    render(<UnavailablePage />);
    expect((await unavailableMetadata()).robots).toEqual({ index: false });
    expect(screen.getByRole("link", { name: "Continue shopping" })).toBeTruthy();
  });
});
