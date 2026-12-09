import { useQuery } from "@tanstack/react-query";
import { cleanup, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderPage, serve } from "./test-utils";
import { request } from "@yuanyuan/api-client";

function Probe({ path, silent = false }: { path: string; silent?: boolean }) {
  const q = useQuery({ queryKey: ["probe", path], queryFn: () => request<unknown>(path), meta: { silentError: silent } });
  return <p>{q.isPending ? "loading" : q.isError ? "failed" : "ok"}</p>;
}

/** 查询失败的全局提示（变更 iteration-5 #859）。 */
describe("QueryErrorNotifier", () => {
  afterEach(() => {
    cleanup();
    document.querySelectorAll(".ant-message").forEach((n) => n.remove());
    vi.unstubAllGlobals();
  });

  it("shows the server message when a query fails", async () => {
    serve({ path: "/api/admin/v1/probe", status: 500, body: { code: "COMMON_INTERNAL", message: "Backend exploded" } });
    renderPage(<Probe path="/api/admin/v1/probe" />);
    expect(await screen.findByText("failed")).toBeTruthy();
    expect(await screen.findByText("Backend exploded")).toBeTruthy();
  });

  it("stays quiet for queries the page handles itself and for 401 / 403", async () => {
    serve(
      { path: "/api/admin/v1/silent", status: 500, body: { code: "COMMON_INTERNAL", message: "Silent failure" } },
      { path: "/api/admin/v1/forbidden", status: 403, body: { code: "COMMON_FORBIDDEN", message: "Forbidden here" } },
    );
    renderPage(
      <>
        <Probe path="/api/admin/v1/silent" silent />
        <Probe path="/api/admin/v1/forbidden" />
      </>,
    );
    await waitFor(() => expect(screen.getAllByText("failed")).toHaveLength(2));
    expect(screen.queryByText("Silent failure")).toBeNull();
    expect(screen.queryByText("Forbidden here")).toBeNull();
  });

  it("shows one toast for the same message from several queries", async () => {
    serve({ path: "/api/admin/v1/down", status: 503, body: { code: "COMMON_UNAVAILABLE", message: "Service unavailable" } });
    renderPage(
      <>
        <Probe path="/api/admin/v1/down/a" />
        <Probe path="/api/admin/v1/down/b" />
      </>,
    );
    await waitFor(() => expect(screen.getAllByText("failed")).toHaveLength(2));
    await waitFor(() => expect(screen.getAllByText("Service unavailable")).toHaveLength(1));
  });
});
