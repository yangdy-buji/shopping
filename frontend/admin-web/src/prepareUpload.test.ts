import { prepareImage } from "@yuanyuan/api-client";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { prepareUpload } from "./prepareUpload";

vi.mock("@yuanyuan/api-client", async (original) => ({ ...(await original<object>()), prepareImage: vi.fn() }));

const file = new File(["x"], "a.jpg", { type: "image/jpeg" });
const small = new File(["y"], "a.jpg", { type: "image/jpeg" });

describe("prepareUpload（cn-#135）", () => {
  beforeEach(() => vi.mocked(prepareImage).mockReset());

  it("用处理后的文件，上限 3000 像素与 10 MB", async () => {
    vi.mocked(prepareImage).mockResolvedValue({ file: small, longestEdge: 3000 });
    expect(await prepareUpload(file)).toEqual({ file: small });
    expect(prepareImage).toHaveBeenCalledWith(file, { maxEdge: 3000, maxBytes: 10 * 1024 * 1024 });
  });

  it("小于 800 像素给出提示但不拦截；读不出尺寸不提示", async () => {
    vi.mocked(prepareImage).mockResolvedValue({ file, longestEdge: 600 });
    expect((await prepareUpload(file)).warning).toContain("600");
    vi.mocked(prepareImage).mockResolvedValue({ file, longestEdge: null });
    expect((await prepareUpload(file)).warning).toBeUndefined();
  });
});
