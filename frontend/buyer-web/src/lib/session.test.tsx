import { cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { useSession } from "./session";

function respond(status: number, body: unknown) {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockResolvedValue(
      new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }),
    ),
  );
}

describe("useSession", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("已登录返回会话", async () => {
    respond(200, { userId: "42", displayName: "Ann" });
    const { result } = renderHook(() => useSession());
    expect(result.current.status).toBe("loading");
    await waitFor(() => expect(result.current).toEqual({ status: "authenticated", session: { userId: "42", displayName: "Ann" } }));
  });

  it("401 视为未登录", async () => {
    respond(401, { code: "AUTH_UNAUTHENTICATED", message: "Sign in" });
    const { result } = renderHook(() => useSession());
    await waitFor(() => expect(result.current.status).toBe("anonymous"));
  });

  it("其他错误保留 ApiError", async () => {
    respond(503, { code: "COMMON_UNAVAILABLE", message: "Busy", traceId: "t1" });
    const { result } = renderHook(() => useSession());
    await waitFor(() => expect(result.current.status).toBe("error"));
  });
});
