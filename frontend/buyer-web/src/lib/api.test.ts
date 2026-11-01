import { afterEach, describe, expect, it, vi } from "vitest";
import { serverFetchPublic } from "./api";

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
  });
});
