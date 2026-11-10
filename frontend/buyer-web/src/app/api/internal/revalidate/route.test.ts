// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { POST } from "./route";

const revalidateTag = vi.hoisted(() => vi.fn());
vi.mock("next/cache", () => ({ revalidateTag }));

const call = (body: unknown, secret?: string) =>
  POST(
    new Request("http://x/api/internal/revalidate", {
      method: "POST",
      headers: secret === undefined ? {} : { "x-revalidate-secret": secret },
      body: typeof body === "string" ? body : JSON.stringify(body),
    }),
  );

describe("POST /api/internal/revalidate", () => {
  beforeEach(() => {
    revalidateTag.mockReset();
    vi.stubEnv("REVALIDATE_SECRET", "s3cret");
  });
  afterEach(() => vi.unstubAllEnvs());

  it("没配密钥时接口不存在", async () => {
    vi.stubEnv("REVALIDATE_SECRET", "");
    expect((await call({ tags: ["cms:help"] }, "")).status).toBe(404);
    expect(revalidateTag).not.toHaveBeenCalled();
  });
  it("密钥错误或缺失 401", async () => {
    expect((await call({ tags: ["cms:help"] }, "wrong")).status).toBe(401);
    expect((await call({ tags: ["cms:help"] })).status).toBe(401);
    expect(revalidateTag).not.toHaveBeenCalled();
  });
  it("只接受内容页标签", async () => {
    for (const tags of [["other"], ["cms:policy:../x"], ["cms:help", 1], [], "cms:help", new Array(11).fill("cms:help")]) {
      expect((await call({ tags }, "s3cret")).status).toBe(400);
    }
    expect((await call("not json", "s3cret")).status).toBe(400);
    expect(revalidateTag).not.toHaveBeenCalled();
  });
  it("立即失效", async () => {
    const res = await call({ tags: ["cms:help", "cms:help:refund-timing", "cms:policy:terms"] }, "s3cret");
    expect(res.status).toBe(200);
    expect(revalidateTag).toHaveBeenCalledWith("cms:policy:terms", { expire: 0 });
    expect(revalidateTag).toHaveBeenCalledTimes(3);
  });
});
