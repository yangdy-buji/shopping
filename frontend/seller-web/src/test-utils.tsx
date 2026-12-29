import { QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import type { ReactElement } from "react";
import { MemoryRouter, Route, Routes } from "react-router";
import { vi } from "vitest";
import { createSellerQueryClient, QueryErrorNotifier } from "./queryClient";

export type Route_ = { method?: string; path: string; status?: number; body?: unknown };
export const calls: { method: string; path: string; body?: unknown; key?: string }[] = [];

/** 按方法 + 路径前缀返回预设响应的 fetch 桩（后注册的更具体路径放前面）。 */
export function serve(...routes: Route_[]) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined, key: new Headers(init?.headers).get("Idempotency-Key") ?? undefined });
      const hit = routes.find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
}

/** 当前打开的最后一个弹窗 / 抽屉（antd 关闭动画在 jsdom 中不结束，旧弹窗可能仍在 DOM 中）。 */
export async function lastDialog() {
  const all = await screen.findAllByRole("dialog");
  return all[all.length - 1];
}

/** 登录会话的响应；缺省店长、美国站。 */
export const session = (over: Record<string, unknown> = {}): Route_ => ({
  path: "/api/seller/v1/auth/session",
  body: {
    staffId: "1",
    name: "Ann",
    role: "OWNER",
    sellerId: "9",
    sellerName: "Acme",
    sellerStatus: "ACTIVE",
    siteCountry: "US",
    siteBusinessZone: "America/Los_Angeles",
    permissions: ["seller:profile", "seller:staff", "seller:product", "seller:order:read", "seller:order:ship", "seller:aftersale", "seller:settlement"],
    ...over,
  },
});

/** 最近一次匹配的写请求。 */
export const lastCall = (method: string, path: string) => calls.filter((c) => c.method === method && c.path.startsWith(`/api/seller/v1${path}`)).at(-1);

/** 带数据层、路由与 antd App 的渲染；extra 为额外路由（用于断言跳转）。 */
export function renderPage(ui: ReactElement, path = "/", extra: Record<string, string> = {}, pattern = path.split("?")[0]) {
  const client = createSellerQueryClient({ retry: false });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <QueryErrorNotifier />
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route path={pattern} element={ui} />
            {Object.entries(extra).map(([p, text]) => (
              <Route key={p} path={p} element={<p>{text}</p>} />
            ))}
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}

/** 打开 antd Select 并点选项。 */
export async function pick(label: string, option: string, root: HTMLElement = document.body) {
  const input = within(root).getByLabelText(label);
  fireEvent.mouseDown(input.closest(".ant-select")!.querySelector(".ant-select-selector, .ant-select-content") ?? input);
  const items = await waitFor(() => {
    const found = Array.from(document.querySelectorAll(".ant-select-item-option, .ant-select-tree-node-content-wrapper")).filter(
      (n) => n.textContent === option,
    );
    if (!found.length) throw new Error(`option ${option} not found`);
    return found;
  });
  fireEvent.click(items[items.length - 1]);
}
