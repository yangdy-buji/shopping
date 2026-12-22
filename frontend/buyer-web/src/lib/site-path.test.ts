import { describe, expect, it } from "vitest";
import { sitePath } from "./site-path";

describe("sitePath（站内路径白名单，防开放跳转）", () => {
  it("普通站内路径原样放行（带查询与锚点）", () => {
    expect(sitePath("/")).toBe("/");
    expect(sitePath("/cart")).toBe("/cart");
    expect(sitePath("/orders?x=1&y=2#top")).toBe("/orders?x=1&y=2#top");
    expect(sitePath("/search?q=a%20b")).toBe("/search?q=a%20b");
  });

  it("拒绝控制字符：浏览器解析 URL 时会去掉 tab / 换行，/\\t/evil.com 变成 //evil.com", () => {
    for (const s of ["/\t/evil.com", "/\n/evil.com", "/\r/evil.com", "/\u0000/evil.com", "/\u001f/x", "/\u007f/x", "/cart\t"]) {
      expect(sitePath(s), JSON.stringify(s)).toBeUndefined();
    }
    // 查询参数解码后的样子（next=/%09/evil.com）
    expect(sitePath(decodeURIComponent("/%09/evil.com"))).toBeUndefined();
    expect(sitePath(decodeURIComponent("/%0a/evil.com"))).toBeUndefined();
    expect(sitePath(decodeURIComponent("/%0d/evil.com"))).toBeUndefined();
  });

  it("拒绝协议相对、反斜杠、绝对地址与非 / 开头", () => {
    for (const s of ["//evil.com", "/\\evil.com", "/\\/evil.com", "\\\\evil.com", "https://evil.com", "javascript:alert(1)", "cart", "", " /cart"]) {
      expect(sitePath(s), JSON.stringify(s)).toBeUndefined();
    }
    expect(sitePath(null)).toBeUndefined();
    expect(sitePath(undefined)).toBeUndefined();
  });

  it("规范化后变成 // 开头的也拒绝（/.//evil.com、/a/..//evil.com 的 pathname 是 //evil.com）", () => {
    expect(sitePath("/.//evil.com")).toBeUndefined();
    expect(sitePath("/a/..//evil.com")).toBeUndefined();
    expect(sitePath("/./cart")).toBe("/cart");
  });
});
