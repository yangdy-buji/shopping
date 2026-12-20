import { QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import { App as AntApp } from "antd";
import { createMemoryRouter, matchRoutes, RouterProvider } from "react-router";
import { describe, expect, it } from "vitest";
import { MENU, type MenuNode } from "./menu";
import { createAdminQueryClient } from "./queryClient";
import { PageOutlet, PAGES } from "./router";
import { serve } from "./test-utils";

const leaves = (nodes: MenuNode[]): MenuNode[] => nodes.flatMap((n) => (n.children ? leaves(n.children) : n.path ? [n] : []));

/** 页面按路由懒加载（review 2026-12-19 P-01）。 */
describe("路由表", () => {
  it("菜单里的每个路径都有对应页面（不落到 404 通配）", () => {
    const missing = leaves(MENU)
      .map((n) => n.path!)
      .filter((path) => {
        const hit = matchRoutes(PAGES, path)?.at(-1)?.route;
        return !hit || hit.path === "*";
      });
    expect(missing).toEqual([]);
  });

  it("路径不重复", () => {
    const paths = PAGES.map((r) => (r.index ? "(index)" : r.path));
    expect(new Set(paths).size).toBe(paths.length);
  });

  it("懒加载页面：下载期间显示加载占位，随后显示页面", async () => {
    serve();
    const router = createMemoryRouter([{ element: <PageOutlet />, children: PAGES }], { initialEntries: ["/account/password"] });
    render(
      <QueryClientProvider client={createAdminQueryClient({ retry: false })}>
        <AntApp>
          <RouterProvider router={router} />
        </AntApp>
      </QueryClientProvider>,
    );
    expect(screen.getByRole("status", { name: "加载中" })).toBeTruthy();
    expect(await screen.findByText("修改密码")).toBeTruthy();
    expect(screen.queryByRole("status", { name: "加载中" })).toBeNull();
  });

  it("403 与 404 不懒加载：直接渲染", () => {
    const router = createMemoryRouter([{ element: <PageOutlet />, children: PAGES }], { initialEntries: ["/no-such-page"] });
    render(<RouterProvider router={router} />);
    expect(screen.getByText("页面不存在")).toBeTruthy();
  });
});
