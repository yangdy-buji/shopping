import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { Button } from "./button";
import { SkipLink } from "./skip-link";
import { Spinner } from "./spinner";
import { TextField } from "./text-field";

describe("基础组件的无障碍语义", () => {
  afterEach(cleanup);

  it("提交中的按钮禁用并标记 busy", () => {
    render(<Button loading>Place order</Button>);
    const button = screen.getByRole("button", { name: "Place order" });
    expect(button.hasAttribute("disabled")).toBe(true);
    expect(button.getAttribute("aria-busy")).toBe("true");
  });

  it("asChild 渲染为链接且不加 disabled", () => {
    render(
      <Button asChild variant="ghost">
        <a href="/cart">Cart</a>
      </Button>,
    );
    const link = screen.getByRole("link", { name: "Cart" });
    expect(link.hasAttribute("disabled")).toBe(false);
  });

  it("输入框关联可见标签、提示与错误", () => {
    render(<TextField label="Email" hint="We'll send a code" error="Enter a valid email" required />);
    const input = screen.getByLabelText(/Email/);
    expect(input.getAttribute("aria-invalid")).toBe("true");
    const describedBy = input.getAttribute("aria-describedby")!.split(" ");
    expect(describedBy.map((id) => document.getElementById(id)?.textContent)).toEqual([
      "We'll send a code",
      "Enter a valid email",
    ]);
  });

  it("无错误时不标记 invalid", () => {
    render(<TextField label="Name" />);
    const input = screen.getByLabelText("Name");
    expect(input.getAttribute("aria-invalid")).toBeNull();
    expect(input.getAttribute("aria-describedby")).toBeNull();
  });

  it("装饰性 spinner 不重复播报", () => {
    render(<Spinner label="" size="sm" />);
    expect(screen.queryByRole("status")).toBeNull();
  });

  it("跳到主内容链接指向 #main", () => {
    render(<SkipLink />);
    expect(screen.getByRole("link", { name: "Skip to main content" }).getAttribute("href")).toBe("#main");
  });
});
