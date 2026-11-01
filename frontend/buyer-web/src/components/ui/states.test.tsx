import { ApiError } from "@yuanyuan/api-client";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { EmptyState, ErrorState, PageSkeleton } from "./states";

describe("状态组件", () => {
  afterEach(cleanup);

  it("骨架屏对读屏器可见", () => {
    render(<PageSkeleton />);
    expect(screen.getByRole("status", { name: "Loading" })).toBeTruthy();
  });

  it("空状态给出下一步操作", () => {
    render(<EmptyState title="Your cart is empty" action={{ label: "Shop now", href: "/" }} />);
    expect(screen.getByRole("heading", { name: "Your cart is empty" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Shop now" }).getAttribute("href")).toBe("/");
  });

  it("错误状态展示后端文案与 traceId，可重试", () => {
    const onRetry = vi.fn();
    const error = new ApiError(503, { code: "COMMON_UNAVAILABLE", message: "Service busy", traceId: "abc123" });
    render(<ErrorState error={error} onRetry={onRetry} />);
    expect(screen.getByRole("alert").textContent).toContain("Service busy");
    expect(screen.getByRole("alert").textContent).toContain("abc123");
    fireEvent.click(screen.getByRole("button"));
    expect(onRetry).toHaveBeenCalledOnce();
  });

  it("未知错误显示通用文案", () => {
    render(<ErrorState error={new Error("boom")} />);
    expect(screen.getByRole("alert").textContent).toContain("Something went wrong");
  });
});
