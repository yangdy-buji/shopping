import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MiniProgramContentOnly } from "./mini-program-content-only";

const state = vi.hoisted(() => ({ ua: "" }));
vi.mock("next/headers", () => ({ headers: async () => new Headers({ "user-agent": state.ua }) }));

const WECHAT = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 MicroMessenger/8.0.50";

afterEach(cleanup);

const visible = (text: string) => getComputedStyle(screen.getByText(text)).display !== "none";

/** 与根布局同样的结构：main 与页头、页脚、同意横幅都是 body 的直接子元素。 */
async function renderPage(ua: string) {
  state.ua = ua;
  const content = await MiniProgramContentOnly({ children: <h1>隐私政策</h1> });
  render(
    <>
      <header>页头</header>
      <main id="main">{content}</main>
      <footer>页脚</footer>
      <section>Cookie 横幅</section>
    </>,
    { container: document.body },
  );
}

describe("小程序里打开政策页（cn-#138）", () => {
  it("小程序 web-view 只显示正文", async () => {
    await renderPage(`${WECHAT} miniProgram/wx0123456789abcdef`);
    expect(visible("隐私政策")).toBe(true);
    for (const hidden of ["页头", "页脚", "Cookie 横幅"]) expect(visible(hidden), hidden).toBe(false);
  });

  it.each([
    ["普通微信浏览器", WECHAT],
    ["电脑浏览器", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/140.0 Safari/537.36"],
    ["没有 User-Agent", ""],
  ])("%s 照常显示页头页脚", async (_name, ua) => {
    await renderPage(ua);
    for (const shown of ["隐私政策", "页头", "页脚", "Cookie 横幅"]) expect(visible(shown), shown).toBe(true);
  });
});
