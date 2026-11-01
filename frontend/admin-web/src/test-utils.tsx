import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render } from "@testing-library/react";
import { App as AntApp } from "antd";
import type { ReactElement } from "react";
import { MemoryRouter, Route, Routes } from "react-router";
import { vi } from "vitest";

export type Route_ = { method?: string; path: string; status?: number; body?: unknown };
export const calls: { method: string; path: string; body?: unknown }[] = [];

/** 按方法 + 路径前缀返回预设响应的 fetch 桩（后注册的更具体路径放前面）。 */
export function serve(...routes: Route_[]) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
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

/** 带数据层、路由与 antd App 的渲染；extra 为额外路由（用于断言跳转）。 */
export function renderPage(ui: ReactElement, path = "/", extra: Record<string, string> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route path={path.split("?")[0]} element={ui} />
            {Object.entries(extra).map(([p, text]) => (
              <Route key={p} path={p} element={<p>{text}</p>} />
            ))}
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}
