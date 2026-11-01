import { cleanup, render } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { JsonLd, siteUrl } from "./json-ld";

describe("结构化数据", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllEnvs();
  });

  it("转义 < 防止闭合 script 标签", () => {
    const { container } = render(<JsonLd data={{ name: "</script><b>x" }} />);
    const html = container.querySelector("script")!.innerHTML;
    expect(html).not.toContain("</script>");
    expect(JSON.parse(html).name).toBe("</script><b>x");
  });

  it("站点地址取 SITE_URL 并去掉末尾斜杠", () => {
    vi.stubEnv("SITE_URL", "https://shop.example.com/");
    expect(siteUrl()).toBe("https://shop.example.com");
  });
});
