import { afterEach, describe, expect, it, vi } from "vitest";
import { serverFetchPublic, viewerCookie } from "./api";

describe("serverFetchPublic", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it("经内网地址调用后端公开接口，且不携带浏览器会话", async () => {
    vi.stubEnv("API_INTERNAL_URL", "http://web:8080");
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } }),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(serverFetchPublic("/api/buyer/v1/products/1")).resolves.toEqual({ ok: true });

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe("http://web:8080/api/buyer/v1/products/1");
    expect(init.credentials).toBe("omit");
    expect(new Headers(init.headers).get("Accept-Language")).toBe("en-US");
  });

  it("可指定界面语言或显式请求头", async () => {
    const fetchMock = vi.fn(async (_url: string, _init: RequestInit) => new Response("{}", { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);
    await serverFetchPublic("/a", { locale: "es-US" });
    await serverFetchPublic("/b", { headers: { "Accept-Language": "fr" } });
    const langs = fetchMock.mock.calls.map(([, init]) => new Headers(init.headers).get("Accept-Language"));
    expect(langs).toEqual(["es-US", "fr"]);
  });
});

describe("viewerCookie", () => {
  it("只带会话这一个 Cookie；没有会话或值不合法时不带", () => {
    expect(viewerCookie("abc-123")).toEqual({ Cookie: "SHOP_SID=abc-123" });
    expect(viewerCookie(undefined)).toEqual({});
    expect(viewerCookie("a; SHOP_CART=x")).toEqual({});
  });
});
