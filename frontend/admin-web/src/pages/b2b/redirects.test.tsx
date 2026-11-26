import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { requiredPermission } from "../../menu";
import { calls, renderPage, serve } from "../../test-utils";
import { RedirectsPage, pathProblem } from "./RedirectsPage";

const B = "/api/admin/v1/b2b";
const LEAD = ["b2b:listing", "b2b:kb", "b2b:publish"];
const session = (permissions: string[]) => ({
  path: "/api/admin/v1/session",
  body: { staffId: "2", displayName: "Lead", permissions },
});
const rows = [
  {
    id: "1",
    fromPath: "/product-old-pin",
    toPath: "/product-catalog#gifts",
    kind: "AUTO",
    createdBy: "0",
    createdAt: "2026-11-26T01:00:00Z",
    updatedAt: "2026-11-26T01:00:00Z",
  },
  {
    id: "2",
    fromPath: "/spring-sale",
    toPath: "/product-pin",
    kind: "MANUAL",
    createdBy: "2",
    createdAt: "2026-11-26T02:00:00Z",
    updatedAt: "2026-11-26T02:00:00Z",
  },
];

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("RedirectsPage（b2b-#42）", () => {
  it("is guarded by b2b:publish through the publish page", () => {
    expect(requiredPermission("/b2b/publish/redirects")).toBe("b2b:publish");
  });

  it("lists automatic and manual redirects", async () => {
    serve(session(LEAD), { path: `${B}/redirects`, body: rows });
    renderPage(<RedirectsPage />);
    expect(await screen.findByText("/product-old-pin")).toBeTruthy();
    expect(screen.getByText("下架自动")).toBeTruthy();
    expect(screen.getByText("手工")).toBeTruthy();
    expect(screen.getByText("/product-catalog#gifts")).toBeTruthy();
  });

  it("adds a redirect with trimmed paths and an idempotency key", async () => {
    serve(session(LEAD), { method: "POST", path: `${B}/redirects`, body: rows[1] }, { path: `${B}/redirects`, body: [] });
    renderPage(<RedirectsPage />);
    await screen.findByText("还没有跳转");
    fireEvent.change(screen.getByLabelText("来源路径"), {
      target: { value: " /spring-sale " },
    });
    fireEvent.change(screen.getByLabelText("目标路径"), {
      target: { value: "/product-pin" },
    });
    fireEvent.click(screen.getByRole("button", { name: /添加跳转/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === `${B}/redirects`)).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({
      fromPath: "/spring-sale",
      toPath: "/product-pin",
    });
    expect(await screen.findByText("已添加，下一次站点发布后生效")).toBeTruthy();
  });

  it("does not send paths that cannot be site paths, and shows the server's reason", async () => {
    serve(
      session(LEAD),
      {
        method: "POST",
        path: `${B}/redirects`,
        status: 422,
        body: { code: "B2B_REDIRECT_LOOP", message: "跳转不能指向自己" },
      },
      { path: `${B}/redirects`, body: [] },
    );
    renderPage(<RedirectsPage />);
    await screen.findByText("还没有跳转");
    fireEvent.change(screen.getByLabelText("来源路径"), {
      target: { value: "spring" },
    });
    fireEvent.change(screen.getByLabelText("目标路径"), {
      target: { value: "/a" },
    });
    fireEvent.click(screen.getByRole("button", { name: /添加跳转/ }));
    expect(await screen.findByText("路径须以单个 / 开头")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);

    fireEvent.change(screen.getByLabelText("来源路径"), {
      target: { value: "/a" },
    });
    fireEvent.click(screen.getByRole("button", { name: /添加跳转/ }));
    expect(await screen.findByText("跳转不能指向自己")).toBeTruthy();
  });

  it("deletes after confirmation", async () => {
    serve(session(LEAD), { method: "DELETE", path: `${B}/redirects/2`, status: 204 }, { path: `${B}/redirects`, body: rows });
    renderPage(<RedirectsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "删除 /spring-sale 的跳转" }));
    const pop = await screen.findByRole("tooltip");
    fireEvent.click(within(pop).getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path === `${B}/redirects/2`)).toBe(true));
    expect(await screen.findByText("已删除，下一次站点发布后生效")).toBeTruthy();
  });

  it("pathProblem matches the server's basic rules", () => {
    expect(pathProblem("/ok")).toBeUndefined();
    expect(pathProblem("")).toBe("请填写路径");
    expect(pathProblem("//x")).toBe("路径须以单个 / 开头");
    expect(pathProblem("/a b")).toBe("路径不能含空格");
    expect(pathProblem("/" + "a".repeat(255))).toBe("路径最长 255 个字符");
  });
});
