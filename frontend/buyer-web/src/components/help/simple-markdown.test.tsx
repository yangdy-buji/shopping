import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { groupArticles } from "@/lib/help";
import { safeHref, SimpleMarkdown } from "./simple-markdown";

describe("帮助文章渲染", () => {
  afterEach(cleanup);

  it("渲染标题、列表、粗体与链接", () => {
    render(
      <SimpleMarkdown source={"Intro [orders](/orders) and **bold**.\n\n## Steps\n\n1. One\n2. Two\n\n- A\n- B\n\nSee [site](https://example.test/x)."} />,
    );
    expect(screen.getByRole("heading", { level: 2, name: "Steps" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "orders" }).getAttribute("href")).toBe("/orders");
    expect(screen.getByText("bold").tagName).toBe("STRONG");
    expect(screen.getAllByRole("list").map((l) => l.tagName)).toEqual(["OL", "UL"]);
    expect(screen.getByRole("link", { name: "site" }).getAttribute("rel")).toContain("noopener");
  });

  it("HTML 按文字显示，不生成元素", () => {
    const { container } = render(<SimpleMarkdown source={'<script>alert(1)</script> <img src=x onerror=alert(1)>'} />);
    expect(container.querySelector("script,img")).toBeNull();
    expect(container.textContent).toContain("<script>alert(1)</script>");
  });

  it("危险链接不可点：javascript、data、协议相对、http", () => {
    for (const href of ["javascript:alert(1)", "data:text/html,x", "//evil.test", "/\\evil.test", "http://example.test", "/\u0001/evil.test", "/.//evil.test"]) {
      expect(safeHref(href)).toBeNull();
    }
    render(<SimpleMarkdown source="[click](javascript:alert(1))" />);
    expect(screen.queryByRole("link")).toBeNull();
  });

  it("目录按分组保持顺序", () => {
    const groups = groupArticles([
      { slug: "a", title: "A", category: "Orders" },
      { slug: "b", title: "B", category: "Shipping" },
      { slug: "c", title: "C", category: "Orders" },
    ], "General");
    expect(groups.map((g) => g.category)).toEqual(["Orders", "Shipping"]);
    expect(groups[0].items.map((i) => i.slug)).toEqual(["a", "c"]);
  });
});
