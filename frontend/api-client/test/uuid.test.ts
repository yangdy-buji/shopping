import { afterEach, describe, expect, it, vi } from "vitest";
import { newIdempotencyKey, randomUuid } from "../src";

const V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

// http 页面（非本机）不是安全上下文：浏览器没有 crypto.randomUUID，只有 getRandomValues
describe("randomUuid", () => {
  const real = globalThis.crypto;
  afterEach(() => vi.unstubAllGlobals());

  it("有 crypto.randomUUID 时直接用", () => {
    vi.stubGlobal("crypto", { randomUUID: () => "11111111-1111-4111-8111-111111111111" });
    expect(randomUuid()).toBe("11111111-1111-4111-8111-111111111111");
  });

  it("没有 crypto.randomUUID 时用 getRandomValues 生成 RFC 4122 v4，不重复", () => {
    vi.stubGlobal("crypto", { getRandomValues: (a: Uint8Array) => real.getRandomValues(a) });
    const seen = new Set<string>();
    for (let i = 0; i < 200; i++) {
      const id = randomUuid();
      expect(id).toMatch(V4);
      seen.add(id);
    }
    expect(seen.size).toBe(200);
    expect(newIdempotencyKey()).toMatch(V4);
  });

  it("版本与变体位固定，其余位原样取自随机数", () => {
    vi.stubGlobal("crypto", { getRandomValues: (a: Uint8Array) => a.fill(0xff) });
    expect(randomUuid()).toBe("ffffffff-ffff-4fff-bfff-ffffffffffff");
    vi.stubGlobal("crypto", { getRandomValues: (a: Uint8Array) => a.fill(0) });
    expect(randomUuid()).toBe("00000000-0000-4000-8000-000000000000");
  });
});
